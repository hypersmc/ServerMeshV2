package com.servermesh.gateway.authority;

import com.servermesh.common.player.AuthorityUpdateRequest;
import com.servermesh.common.player.PlayerAuthorityRequest;
import com.servermesh.common.player.PlayerInputFrame;
import com.servermesh.common.player.PlayerShadowUpdateRequest;
import com.servermesh.common.player.PlayerSnapshot;
import com.servermesh.gateway.player.GatewayPlayerSnapshots;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.common.protocol.Ack;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

public final class AuthorityRouter {
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final PlayerDimensionManager dimensionManager;
    private final Map<UUID, String> authoritativeShardByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicLong> sequenceByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastHandoffMillisByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Set<String>> shadowedShardIdsByPlayer = new ConcurrentHashMap<>();
    private final Map<String, Long> lastShadowUpdateMillis = new ConcurrentHashMap<>();
    private final Set<UUID> frozenPlayers = ConcurrentHashMap.newKeySet();
    private volatile Predicate<UUID> externallyHeldPlayer = ignored -> false;

    public AuthorityRouter(GatewayConfig config, RegionDirectory directory, MeshNodeClient shardClient, ShardHealthMonitor healthMonitor) {
        this(config, directory, shardClient, healthMonitor, new PlayerDimensionManager(config));
    }

    public AuthorityRouter(GatewayConfig config, RegionDirectory directory, MeshNodeClient shardClient, ShardHealthMonitor healthMonitor, PlayerDimensionManager dimensionManager) {
        this.config = config;
        this.directory = directory;
        this.shardClient = shardClient;
        this.healthMonitor = healthMonitor;
        this.dimensionManager = dimensionManager;
    }

    public void setExternallyHeldPlayerPredicate(Predicate<UUID> predicate) {
        externallyHeldPlayer = predicate == null ? ignored -> false : predicate;
    }

    public void playerJoined(Player player, Pos spawn) {
        String dimension = dimensionManager.dimension(player);
        ShardRoute owner = directory.ownerForBlock(dimension, spawn.x(), spawn.z());
        authoritativeShardByPlayer.put(player.getUuid(), owner.shardId());
        frozenPlayers.remove(player.getUuid());
        sequenceByPlayer.put(player.getUuid(), new AtomicLong());
        lastHandoffMillisByPlayer.put(player.getUuid(), 0L);
        shadowedShardIdsByPlayer.put(player.getUuid(), ConcurrentHashMap.newKeySet());

        PlayerSnapshot snapshot = GatewayPlayerSnapshots.snapshot(player, spawn, true, 0L, owner.shardId(), dimension);
        if (healthMonitor.isOnline(owner.shardId())) {
            PlayerAuthorityRequest request = new PlayerAuthorityRequest(
                    player.getUuid(),
                    "join-" + player.getUuid(),
                    null,
                    owner.shardId(),
                    snapshot,
                    "initial-spawn"
            );
            try {
                Ack ack = shardClient.promotePlayer(owner, request);
                if (!ack.ok()) {
                    player.sendMessage(Component.text("ServerMesh authority promote rejected by " + owner.shardId() + ": " + ack.message()));
                }
            } catch (Exception e) {
                // Keep the old compatibility endpoint as a fallback so a single dead/new endpoint does not prevent login.
                shardClient.promote(owner, new AuthorityUpdateRequest(player.getUuid(), GatewayPlayerSnapshots.pose(spawn), "initial-spawn-fallback"));
                System.err.printf("[gateway] player promote fallback for %s on %s: %s%n", player.getUsername(), owner.shardId(), e.getMessage());
            }
        } else if (config.freezePlayersWhenAuthorityShardUnavailable) {
            frozenPlayers.add(player.getUuid());
            if (!config.playerStatusTitlesEnabled) player.sendMessage(Component.text("ServerMesh authority shard unavailable at login: " + owner.shardId()));
        }
        replicateShadows(player, spawn, true, owner.shardId(), 0L);
        if (!config.playerStatusTitlesEnabled) player.sendMessage(Component.text("ServerMesh authority: " + owner.shardId()));
    }

    public void playerMoved(Player player, Pos newPosition, boolean onGround) {
        UUID playerId = player.getUuid();
        String dimension = dimensionManager.dimension(player);
        ShardRoute rawOwner = directory.ownerForBlock(dimension, newPosition.x(), newPosition.z());
        String previousShardId = authoritativeShardByPlayer.get(playerId);

        if (previousShardId != null && directory.byId(dimension, previousShardId).isEmpty()) {
            rebindCrossDimensionAuthority(player, dimension, previousShardId, rawOwner, newPosition, onGround);
            previousShardId = authoritativeShardByPlayer.get(playerId);
        }

        if (previousShardId == null) {
            playerJoined(player, newPosition);
            previousShardId = rawOwner.shardId();
        }

        if (config.freezePlayersWhenAuthorityShardUnavailable && previousShardId != null && !healthMonitor.isOnline(previousShardId)) {
            frozenPlayers.add(playerId);
            if (!config.playerStatusTitlesEnabled) player.sendActionBar(Component.text(frozenReason(player)));
            return;
        }

        ShardRoute owner = chooseAuthorityOwner(dimension, previousShardId, rawOwner, newPosition);
        logAuthorityDecision(dimension, newPosition, previousShardId, rawOwner, owner);

        if (!healthMonitor.isOnline(owner.shardId())) {
            if (!config.playerStatusTitlesEnabled) player.sendActionBar(Component.text("Mesh shard unavailable: " + owner.shardId()
                    + " (" + healthMonitor.stateName(owner.shardId()) + ") | x=" + String.format("%.1f", newPosition.x())));
            return;
        }

        if (!owner.shardId().equals(previousShardId)) {
            final String previousShardIdForLambda = previousShardId;
            final String dimensionForLambda = dimension;
            if (!canHandoffNow(playerId)) {
                System.out.printf("[gateway] authority-route dimension=%s position=%.2f,%.2f,%.2f currentAuthority=%s bestOwner=%s routeSpecificity=%s handoffDecision=cooldown-wait%n",
                        dimension, newPosition.x(), newPosition.y(), newPosition.z(), previousShardIdForLambda,
                        owner.shardId(), routeSpecificity(owner));
                long sequence = directory.byId(dimensionForLambda, previousShardIdForLambda)
                        .filter(previous -> healthMonitor.isOnline(previous.shardId()))
                        .map(previous -> routeInput(player, previous, newPosition, onGround))
                        .orElseGet(() -> currentSequence(playerId));
                replicateShadows(player, newPosition, onGround, previousShardIdForLambda, sequence);
                if (!config.playerStatusTitlesEnabled) player.sendActionBar(Component.text("Mesh shard: " + previousShardIdForLambda + " | border cooldown | x=" + String.format("%.1f", newPosition.x())));
                return;
            }
            boolean handedOff = handoff(player, previousShardIdForLambda, owner, newPosition, onGround);
            if (!handedOff) {
                // Failed handoffs must still enter cooldown. Otherwise a route/config identity mismatch
                // or temporarily unavailable target endpoint spams /player/prepareImport every movement tick.
                lastHandoffMillisByPlayer.put(playerId, System.currentTimeMillis());
                directory.byId(dimensionForLambda, previousShardIdForLambda)
                        .filter(previous -> healthMonitor.isOnline(previous.shardId()))
                        .ifPresent(previous -> routeInput(player, previous, newPosition, onGround));
                if (!config.playerStatusTitlesEnabled) player.sendActionBar(Component.text("Mesh shard: " + previousShardIdForLambda + " | handoff pending/failed | x=" + String.format("%.1f", newPosition.x())));
                return;
            }
        }

        // Re-read after handoff because the owner may have changed.
        String activeShardId = authoritativeShardByPlayer.getOrDefault(playerId, owner.shardId());
        ShardRoute activeOwner = directory.byId(dimension, activeShardId).orElse(owner);
        long sequence = routeInput(player, activeOwner, newPosition, onGround);
        Set<String> shadows = replicateShadows(player, newPosition, onGround, activeOwner.shardId(), sequence);
        if (!config.playerStatusTitlesEnabled) player.sendActionBar(Component.text("Mesh shard: " + activeOwner.shardId()
                + " | shadows: " + (shadows.isEmpty() ? "none" : String.join(",", shadows))
                + " | x=" + String.format("%.1f", newPosition.x())));
    }

    /**
     * Moves semantic authority to the shard owning a resolved death-respawn
     * position. Respawns are not ordinary border movement and must not be held
     * by the normal handoff cooldown.
     */
    public boolean playerRespawned(Player player, Pos respawnPosition) {
        if (player == null || respawnPosition == null) return false;
        UUID playerId = player.getUuid();
        String dimension = dimensionManager.dimension(player);
        ShardRoute owner = directory.ownerForBlock(dimension, respawnPosition.x(), respawnPosition.z());
        if (!healthMonitor.isOnline(owner.shardId())) return false;

        String previousShardId = authoritativeShardByPlayer.get(playerId);
        if (previousShardId == null || previousShardId.isBlank()) {
            playerJoined(player, respawnPosition);
            previousShardId = authoritativeShardByPlayer.get(playerId);
        }
        if (owner.shardId().equals(previousShardId)) {
            long sequence = routeInput(player, owner, respawnPosition, true);
            replicateShadows(player, respawnPosition, true, owner.shardId(), sequence);
            return true;
        }
        if (!handoff(player, previousShardId, owner, respawnPosition, true)) return false;
        long sequence = routeInput(player, owner, respawnPosition, true);
        replicateShadows(player, respawnPosition, true, owner.shardId(), sequence);
        return true;
    }

    public void playerLeft(Player player) {
        UUID playerId = player.getUuid();
        String shardId = authoritativeShardByPlayer.remove(playerId);
        sequenceByPlayer.remove(playerId);
        lastHandoffMillisByPlayer.remove(playerId);
        frozenPlayers.remove(playerId);
        lastShadowUpdateMillis.keySet().removeIf(key -> key.startsWith(playerId + "|"));
        Set<String> shadows = shadowedShardIdsByPlayer.remove(playerId);

        String dimension = dimensionManager.dimension(player);
        PlayerSnapshot snapshot = GatewayPlayerSnapshots.snapshot(player, player.getPosition(), true, 0L, shardId == null ? "" : shardId, dimension);
        if (shardId != null) {
            directory.byId(dimension, shardId).ifPresent(shard -> {
                if (healthMonitor.isOnline(shard.shardId())) {
                    try {
                        shardClient.demotePlayer(shard, new PlayerAuthorityRequest(playerId, "leave-" + playerId, shardId, null, snapshot, "disconnect"));
                    } catch (Exception e) {
                        shardClient.demote(shard, new AuthorityUpdateRequest(playerId, GatewayPlayerSnapshots.pose(player.getPosition()), "disconnect-fallback"));
                    }
                }
            });
        }

        if (shadows != null) {
            for (String shadowShardId : shadows) {
                directory.byId(dimension, shadowShardId).ifPresent(shard -> {
                    if (healthMonitor.isOnline(shard.shardId())) {
                        shardClient.shadowPlayer(shard, new PlayerShadowUpdateRequest(playerId, shardId, shard.shardId(), snapshot, true, "disconnect"));
                    }
                });
            }
        }
    }


    public String authorityShardId(UUID playerId) {
        return authoritativeShardByPlayer.get(playerId);
    }

    public Optional<ShardRoute> authorityRoute(UUID playerId, String dimension) {
        String shardId = authorityShardId(playerId);
        if (shardId == null || shardId.isBlank()) {
            return Optional.empty();
        }
        return directory.byId(dimension, shardId);
    }

    public String authorityDimension(UUID playerId) {
        String shardId = authorityShardId(playerId);
        return shardId == null ? null : directory.byId(shardId).map(ShardRoute::dimension).orElse(null);
    }

    /** Pushes non-positional gateway player state, such as a test-suite game-mode change, to Paper authority. */
    public boolean syncPlayerState(Player player, String reason) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        String dimension = dimensionManager.dimension(player);
        String shardId = authorityShardId(player.getUuid());
        Optional<ShardRoute> route = shardId == null ? Optional.empty() : directory.byId(dimension, shardId);
        if (route.isEmpty() || !healthMonitor.isOnline(route.get().shardId())) {
            return false;
        }
        routeInput(player, route.get(), player.getPosition(), player.isOnGround());
        return true;
    }

    public long currentInputSequence(UUID playerId) {
        return currentSequence(playerId);
    }

    public boolean shouldFreezeMovement(Player player, Pos nextPosition) {
        if (!config.freezePlayersWhenAuthorityShardUnavailable) {
            return false;
        }
        String authorityShardId = authoritativeShardByPlayer.get(player.getUuid());
        if (authorityShardId == null) {
            return false;
        }
        if (healthMonitor.isOnline(authorityShardId)) {
            frozenPlayers.remove(player.getUuid());
            return false;
        }
        frozenPlayers.add(player.getUuid());
        return true;
    }

    public boolean isPlayerFrozen(Player player) {
        return frozenPlayers.contains(player.getUuid()) || shouldFreezeMovement(player, player.getPosition());
    }

    public String frozenReason(Player player) {
        String authorityShardId = authoritativeShardByPlayer.get(player.getUuid());
        if (authorityShardId == null) {
            return "Mesh player frozen: no authority shard";
        }
        return "Mesh player frozen: authority shard " + authorityShardId + " is " + healthMonitor.stateName(authorityShardId);
    }

    public void onShardUnavailable(String shardId, String stateName) {
        if (config.clearStaleStateWhenShardUnavailable) {
            for (Set<String> shadows : shadowedShardIdsByPlayer.values()) {
                shadows.remove(shardId);
            }
            lastShadowUpdateMillis.keySet().removeIf(key -> key.endsWith("|" + shardId));
        }

        for (Player player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            String authorityShardId = authoritativeShardByPlayer.get(player.getUuid());
            if (shardId.equals(authorityShardId) && config.freezePlayersWhenAuthorityShardUnavailable) {
                frozenPlayers.add(player.getUuid());
                if (!config.playerStatusTitlesEnabled) player.sendMessage(Component.text("ServerMesh froze you because your authority shard is " + stateName + ": " + shardId));
                if (!config.playerStatusTitlesEnabled) player.sendActionBar(Component.text(frozenReason(player)));
            }
        }
    }

    public void onShardOnline(String shardId) {
        if (!config.repromotePlayersAfterAuthorityShardRecovery) {
            return;
        }
        for (Player player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            String authorityShardId = authoritativeShardByPlayer.get(player.getUuid());
            if (!shardId.equals(authorityShardId) || externallyHeldPlayer.test(player.getUuid())) {
                continue;
            }
            String dimension = dimensionManager.dimension(player);
            directory.byId(dimension, shardId).ifPresent(shard -> rePromoteRecoveredAuthority(player, shard));
        }
    }

    private void rePromoteRecoveredAuthority(Player player, ShardRoute shard) {
        UUID playerId = player.getUuid();
        long sequence = currentSequence(playerId);
        String dimension = dimensionManager.dimension(player);
        PlayerSnapshot snapshot = GatewayPlayerSnapshots.snapshot(player, player.getPosition(), player.isOnGround(), sequence, shard.shardId(), dimension);
        PlayerAuthorityRequest request = new PlayerAuthorityRequest(
                playerId,
                "recovery-" + playerId + "-" + System.currentTimeMillis(),
                null,
                shard.shardId(),
                snapshot,
                "authority-shard-recovered"
        );
        try {
            Ack ack = shardClient.promotePlayer(shard, request);
            if (ack.ok()) {
                frozenPlayers.remove(playerId);
                routeInput(player, shard, player.getPosition(), player.isOnGround());
                replicateShadows(player, player.getPosition(), player.isOnGround(), shard.shardId(), currentSequence(playerId));
                if (!config.playerStatusTitlesEnabled) player.sendMessage(Component.text("ServerMesh authority restored on " + shard.shardId()));
                System.out.printf("[gateway] restored player authority for %s on recovered shard %s%n",
                        player.getUsername(), shard.shardId());
            } else {
                frozenPlayers.add(playerId);
                player.sendMessage(Component.text("ServerMesh authority restore rejected by " + shard.shardId() + ": " + ack.message()));
            }
        } catch (Exception e) {
            frozenPlayers.add(playerId);
            System.err.printf("[gateway] failed to restore player authority for %s on %s: %s%n",
                    player.getUsername(), shard.shardId(), e.getMessage());
        }
    }

    private void rebindCrossDimensionAuthority(Player player,
                                               String dimension,
                                               String staleShardId,
                                               ShardRoute correctOwner,
                                               Pos position,
                                               boolean onGround) {
        UUID playerId = player.getUuid();
        ShardRoute staleRoute = directory.byId(staleShardId).orElse(null);
        String staleDimension = staleRoute == null ? "unknown" : staleRoute.dimension();
        System.err.printf("[gateway] authority dimension guard rebinding %s: shard=%s dimension=%s but player dimension=%s; correct owner=%s%n",
                player.getUsername(), staleShardId, staleDimension, dimension, correctOwner.shardId());

        if (staleRoute != null && healthMonitor.isOnline(staleRoute.shardId())) {
            try {
                PlayerSnapshot staleSnapshot = GatewayPlayerSnapshots.snapshot(
                        player, position, onGround, currentSequence(playerId), staleShardId, staleRoute.dimension());
                shardClient.demotePlayer(staleRoute, new PlayerAuthorityRequest(
                        playerId,
                        "dimension-guard-" + playerId + "-" + System.currentTimeMillis(),
                        staleShardId,
                        correctOwner.shardId(),
                        staleSnapshot,
                        "cross-dimension-authority-guard"
                ));
            } catch (Exception e) {
                System.err.printf("[gateway] authority dimension guard stale demote failed for %s on %s: %s%n",
                        player.getUsername(), staleShardId, e.getMessage());
            }
        }

        authoritativeShardByPlayer.remove(playerId);
        sequenceByPlayer.remove(playerId);
        lastHandoffMillisByPlayer.remove(playerId);
        lastShadowUpdateMillis.keySet().removeIf(key -> key.startsWith(playerId + "|"));
        shadowedShardIdsByPlayer.remove(playerId);
        frozenPlayers.remove(playerId);
        playerJoined(player, position);
        if (!config.playerStatusTitlesEnabled) player.sendMessage(Component.text("ServerMesh corrected stale cross-dimension authority "
                + staleShardId + " -> " + correctOwner.shardId()));
    }

    private ShardRoute chooseAuthorityOwner(String dimension, String previousShardId, ShardRoute bestOwner, Pos position) {
        // RegionDirectory already resolves overlapping same-dimension routes by smallest matching area.
        // A broader previous route must never override that result merely because its bounds also contain
        // the player. Hysteresis is only allowed between equally specific routes.
        if (previousShardId == null || previousShardId.equals(bestOwner.shardId())) {
            return bestOwner;
        }
        ShardRoute previous = directory.byId(dimension, previousShardId).orElse(null);
        if (previous == null || !healthMonitor.isOnline(previous.shardId())) {
            return bestOwner;
        }
        if (routeArea(previous) == routeArea(bestOwner)
                && previous.bounds().containsBlockExpanded(position.x(), position.z(), config.handoffHysteresisBlocks)) {
            return previous;
        }
        return bestOwner;
    }

    private void logAuthorityDecision(String dimension,
                                      Pos position,
                                      String currentAuthority,
                                      ShardRoute bestOwner,
                                      ShardRoute chosenOwner) {
        if (currentAuthority != null && currentAuthority.equals(bestOwner.shardId())) {
            return;
        }
        String decision;
        if (currentAuthority == null) {
            decision = "initial-owner";
        } else if (!chosenOwner.shardId().equals(currentAuthority)) {
            decision = "handoff-to-most-specific";
        } else {
            decision = "retain-current";
        }
        System.out.printf("[gateway] authority-route dimension=%s position=%.2f,%.2f,%.2f currentAuthority=%s bestOwner=%s routeSpecificity=%s handoffDecision=%s%n",
                dimension, position.x(), position.y(), position.z(),
                currentAuthority == null ? "none" : currentAuthority,
                bestOwner.shardId(), routeSpecificity(bestOwner), decision);
    }

    private static String routeSpecificity(ShardRoute route) {
        return "area=" + routeArea(route) + ",bounds=[" + route.bounds().minX() + ".." + route.bounds().maxX()
                + "," + route.bounds().minZ() + ".." + route.bounds().maxZ() + "]";
    }

    private static long routeArea(ShardRoute route) {
        long width = Math.max(1L, (long) route.bounds().maxX() - route.bounds().minX() + 1L);
        long depth = Math.max(1L, (long) route.bounds().maxZ() - route.bounds().minZ() + 1L);
        return width > Long.MAX_VALUE / depth ? Long.MAX_VALUE : width * depth;
    }

    private boolean canHandoffNow(UUID playerId) {
        long now = System.currentTimeMillis();
        long cooldown = Math.max(0L, config.handoffCooldownMillis);
        long last = lastHandoffMillisByPlayer.getOrDefault(playerId, 0L);
        return now - last >= cooldown;
    }

    private long routeInput(Player player, ShardRoute owner, Pos position, boolean onGround) {
        long sequence = sequenceByPlayer.computeIfAbsent(player.getUuid(), ignored -> new AtomicLong()).incrementAndGet();
        String dimension = dimensionManager.dimension(player);
        shardClient.input(owner, new PlayerInputFrame(player.getUuid(), sequence, dimension, GatewayPlayerSnapshots.pose(position), onGround, GatewayPlayerSnapshots.snapshot(player, position, onGround, sequence, owner.shardId(), dimension)));
        return sequence;
    }

    private boolean handoff(Player player, String previousShardId, ShardRoute newOwner, Pos position, boolean onGround) {
        UUID playerId = player.getUuid();
        long sequence = currentSequence(playerId);
        String transferId = "player-" + playerId + "-" + System.currentTimeMillis();
        String dimension = dimensionManager.dimension(player);
        PlayerSnapshot snapshot = GatewayPlayerSnapshots.snapshot(player, position, onGround, sequence, newOwner.shardId(), dimension);
        PlayerAuthorityRequest request = new PlayerAuthorityRequest(
                playerId,
                transferId,
                previousShardId,
                newOwner.shardId(),
                snapshot,
                "seamless-border-crossing"
        );

        try {
            Ack prepared = shardClient.preparePlayerImport(newOwner, request);
            if (!prepared.ok()) {
                player.sendMessage(Component.text("ServerMesh player handoff prepare rejected by " + newOwner.shardId() + ": " + prepared.message()));
                return false;
            }
            Ack promoted = shardClient.promotePlayer(newOwner, request);
            if (!promoted.ok()) {
                player.sendMessage(Component.text("ServerMesh player handoff promote rejected by " + newOwner.shardId() + ": " + promoted.message()));
                return false;
            }
        } catch (Exception e) {
            player.sendMessage(Component.text("ServerMesh player handoff failed: " + previousShardId + " -> " + newOwner.shardId() + " (" + e.getMessage() + ")"));
            System.err.printf("[gateway] player handoff failed %s: %s -> %s: %s%n", player.getUsername(), previousShardId, newOwner.shardId(), e.getMessage());
            return false;
        }

        directory.byId(dimension, previousShardId).ifPresent(oldOwner -> {
            if (healthMonitor.isOnline(oldOwner.shardId())) {
                try {
                    shardClient.demotePlayer(oldOwner, new PlayerAuthorityRequest(
                            playerId,
                            transferId,
                            oldOwner.shardId(),
                            newOwner.shardId(),
                            snapshot,
                            "authority-moved-to-" + newOwner.shardId()
                    ));
                } catch (Exception e) {
                    shardClient.demote(oldOwner, new AuthorityUpdateRequest(playerId, GatewayPlayerSnapshots.pose(position), "authority-moved-to-" + newOwner.shardId() + "-fallback"));
                    System.err.printf("[gateway] player demote fallback %s on %s: %s%n", player.getUsername(), oldOwner.shardId(), e.getMessage());
                }
            }
        });

        authoritativeShardByPlayer.put(playerId, newOwner.shardId());
        lastHandoffMillisByPlayer.put(playerId, System.currentTimeMillis());
        if (!config.playerStatusTitlesEnabled) player.sendMessage(Component.text("ServerMesh player authority handoff: " + previousShardId + " -> " + newOwner.shardId()));
        System.out.printf("[gateway] player authority handoff %s: %s -> %s at %.2f %.2f %.2f%n",
                player.getUsername(), previousShardId, newOwner.shardId(), position.x(), position.y(), position.z());
        return true;
    }

    private Set<String> replicateShadows(Player player, Pos position, boolean onGround, String authorityShardId, long sequence) {
        UUID playerId = player.getUuid();
        String dimension = dimensionManager.dimension(player);
        PlayerSnapshot snapshot = GatewayPlayerSnapshots.snapshot(player, position, onGround, sequence, authorityShardId, dimension);
        Set<String> desired = new HashSet<>();

        for (ShardRoute shard : directory.shards(dimension)) {
            if (shard.shardId().equals(authorityShardId)) continue;
            if (!healthMonitor.isOnline(shard.shardId())) continue;
            if (!shard.bounds().containsBlockExpanded(position.x(), position.z(), config.playerShadowRadiusBlocks)) continue;
            desired.add(shard.shardId());
            maybeSendShadow(playerId, authorityShardId, shard, snapshot, false, "near-border-shadow");
        }

        Set<String> current = shadowedShardIdsByPlayer.computeIfAbsent(playerId, ignored -> ConcurrentHashMap.newKeySet());
        for (String previouslyShadowed : Set.copyOf(current)) {
            if (desired.contains(previouslyShadowed)) continue;
            directory.byId(dimension, previouslyShadowed).ifPresent(shard -> {
                if (healthMonitor.isOnline(shard.shardId())) {
                    maybeSendShadow(playerId, authorityShardId, shard, snapshot, true, "left-shadow-radius");
                }
            });
            current.remove(previouslyShadowed);
        }
        current.addAll(desired);
        return Set.copyOf(current);
    }

    private void maybeSendShadow(UUID playerId, String sourceShardId, ShardRoute targetShard, PlayerSnapshot snapshot, boolean remove, String reason) {
        long now = System.currentTimeMillis();
        String key = playerId + "|" + targetShard.shardId();
        if (!remove) {
            long interval = Math.max(0L, config.playerShadowUpdateIntervalMillis);
            long last = lastShadowUpdateMillis.getOrDefault(key, 0L);
            if (now - last < interval) {
                return;
            }
            lastShadowUpdateMillis.put(key, now);
        } else {
            lastShadowUpdateMillis.remove(key);
        }

        shardClient.shadowPlayer(targetShard, new PlayerShadowUpdateRequest(
                playerId,
                sourceShardId,
                targetShard.shardId(),
                snapshot,
                remove,
                reason
        ));
    }

    private long currentSequence(UUID playerId) {
        AtomicLong sequence = sequenceByPlayer.get(playerId);
        return sequence == null ? 0L : sequence.get();
    }
}