package com.servermesh.paper.player;

import com.servermesh.common.player.AuthorityUpdateRequest;
import com.servermesh.common.player.MeshPlayerSnapshot;
import com.servermesh.common.player.PlayerAuthorityRequest;
import com.servermesh.common.player.PlayerDamageRequest;
import com.servermesh.common.player.PlayerDamageResponse;
import com.servermesh.common.player.PlayerFoodRequest;
import com.servermesh.common.player.PlayerFoodResponse;
import com.servermesh.common.player.PlayerDebugResponse;
import com.servermesh.common.player.PlayerInputFrame;
import com.servermesh.common.player.PlayerPose;
import com.servermesh.common.player.PlayerRespawnRequest;
import com.servermesh.common.player.PlayerRespawnResponse;
import com.servermesh.common.player.PlayerShadowUpdateRequest;
import com.servermesh.common.player.PlayerSnapshot;
import com.servermesh.common.player.PlayerStreamRequest;
import com.servermesh.common.player.PlayerStreamResponse;
import com.servermesh.common.protocol.Ack;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.paper.config.PaperNodeConfig;

import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Owns Paper-adapter mesh player authority state.
 *
 * This service owns the semantic gateway-visible mesh-player record. Starting with
 * v0.2.1.1, a verified private backend connection mirrors its genuine CraftPlayer pose,
 * game mode, health, food, absorption, flight, and experience into that same record.
 * Legacy semantic simulation remains active only for players without a real backend session.
 */
public final class PaperPlayerAuthorityService {
    private final Supplier<PaperNodeConfig> configSupplier;
    private final Consumer<ChunkTouch> chunkToucher;

    private final Map<UUID, PlayerRecord> authorityPlayers = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerRecord> shadowPlayers = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerRecord> preparedPlayers = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastInputSequence = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastPlayerDamageAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastNaturalRegenAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastFoodSequence = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerFoodResponse> lastFoodResponse = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> realBackendPlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, PendingRealBackendWrite> pendingRealBackendWrites = new ConcurrentHashMap<>();

    public PaperPlayerAuthorityService(Supplier<PaperNodeConfig> configSupplier, Consumer<ChunkTouch> chunkToucher) {
        this.configSupplier = configSupplier;
        this.chunkToucher = chunkToucher;
    }

    public int authorityCount() { return authorityPlayers.size(); }
    public int shadowCount() { return shadowPlayers.size(); }
    public int preparedCount() { return preparedPlayers.size(); }
    public List<MeshPlayerSnapshot> authoritySnapshots() { return snapshots(authorityPlayers); }
    public List<MeshPlayerSnapshot> shadowSnapshots() { return snapshots(shadowPlayers); }
    public List<MeshPlayerSnapshot> preparedSnapshots() { return snapshots(preparedPlayers); }

    public PlayerDebugResponse debugPlayers() {
        PaperNodeConfig config = config();
        return new PlayerDebugResponse(config.shardId, authoritySnapshots(), shadowSnapshots(), preparedSnapshots());
    }

    public Ack compatibilityPromote(AuthorityUpdateRequest request) {
        PaperNodeConfig config = config();
        PlayerSnapshot snapshot = new PlayerSnapshot(
                request.playerId(), request.playerId().toString(), 0L, config.dimension, request.pose(), true,
                config.shardId, 20.0D, 20.0D, 20, 5.0F, 0.0D, 0.0D, 0.0D,
                "survival", false, false, 0, 0.0F, true, System.currentTimeMillis());
        authorityPlayers.put(request.playerId(), PlayerRecord.fromSnapshot(snapshot, "authority-compat"));
        lastNaturalRegenAt.put(request.playerId(), System.currentTimeMillis());
        lastFoodSequence.remove(request.playerId());
        lastFoodResponse.remove(request.playerId());
        return Ack.ok("promoted on Paper shard " + config.shardId);
    }

    public Ack compatibilityDemote(AuthorityUpdateRequest request) {
        PaperNodeConfig config = config();
        authorityPlayers.remove(request.playerId());
        realBackendPlayers.remove(request.playerId());
        pendingRealBackendWrites.remove(request.playerId());
        lastInputSequence.remove(request.playerId());
        lastNaturalRegenAt.remove(request.playerId());
        lastFoodSequence.remove(request.playerId());
        lastFoodResponse.remove(request.playerId());
        return Ack.ok("demoted on Paper shard " + config.shardId);
    }

    public PlayerStreamResponse playersNear(PlayerStreamRequest request) {
        PaperNodeConfig config = config();
        double radiusSq = request.radiusBlocks() * request.radiusBlocks();
        Map<UUID, MeshPlayerSnapshot> nearby = new LinkedHashMap<>();
        authorityPlayers.values().stream()
                .map(record -> record.snapshot(config.shardId))
                .filter(snapshot -> distanceSq(snapshot.pose().x(), snapshot.pose().y(), snapshot.pose().z(),
                        request.centerX(), request.centerY(), request.centerZ()) <= radiusSq)
                .forEach(snapshot -> nearby.put(snapshot.playerId(), snapshot));
        if (request.includeShadows()) {
            shadowPlayers.values().stream()
                    .map(record -> record.snapshot(config.shardId))
                    .filter(snapshot -> distanceSq(snapshot.pose().x(), snapshot.pose().y(), snapshot.pose().z(),
                            request.centerX(), request.centerY(), request.centerZ()) <= radiusSq)
                    .forEach(snapshot -> nearby.putIfAbsent(snapshot.playerId(), snapshot));
        }
        return new PlayerStreamResponse(config.shardId, config.dimension, List.copyOf(nearby.values()));
    }

    public Ack preparePlayerImport(PlayerAuthorityRequest request) {
        PaperNodeConfig config = config();
        Ack validation = validatePlayerAuthorityRequest(request, true);
        if (!validation.ok()) return validation;
        touch(request.snapshot().pose().x(), request.snapshot().pose().z(), "player-prepare");
        PlayerRecord record = PlayerRecord.fromSnapshot(request.snapshot(), "prepared");
        preparedPlayers.put(request.playerId(), record);
        shadowPlayers.put(request.playerId(), record.withState("shadow-prepared"));
        return Ack.ok("prepared player import on Paper shard " + config.shardId);
    }

    public Ack promotePlayer(PlayerAuthorityRequest request) {
        PaperNodeConfig config = config();
        Ack validation = validatePlayerAuthorityRequest(request, true);
        if (!validation.ok()) return validation;
        touch(request.snapshot().pose().x(), request.snapshot().pose().z(), "player-promote");
        PlayerRecord prepared = preparedPlayers.remove(request.playerId());
        PlayerRecord record = prepared == null
                ? PlayerRecord.fromSnapshot(request.snapshot(), "authority")
                : prepared.mergeSnapshot(request.snapshot(), "authority", true);
        authorityPlayers.put(request.playerId(), record);
        shadowPlayers.remove(request.playerId());
        lastInputSequence.put(request.playerId(), request.snapshot().sequence());
        lastNaturalRegenAt.put(request.playerId(), System.currentTimeMillis());
        lastFoodSequence.remove(request.playerId());
        lastFoodResponse.remove(request.playerId());
        return Ack.ok("player authority promoted on Paper shard " + config.shardId);
    }

    public Ack demotePlayer(PlayerAuthorityRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.playerId() == null) return Ack.fail("missing player id");
        authorityPlayers.remove(request.playerId());
        realBackendPlayers.remove(request.playerId());
        pendingRealBackendWrites.remove(request.playerId());
        preparedPlayers.remove(request.playerId());
        lastInputSequence.remove(request.playerId());
        lastNaturalRegenAt.remove(request.playerId());
        lastFoodSequence.remove(request.playerId());
        lastFoodResponse.remove(request.playerId());
        if (request.snapshot() != null) {
            touch(request.snapshot().pose().x(), request.snapshot().pose().z(), "player-demote-shadow");
            shadowPlayers.put(request.playerId(), PlayerRecord.fromSnapshot(request.snapshot(), "shadow-after-demote"));
        }
        return Ack.ok("player authority demoted on Paper shard " + config.shardId);
    }

    public Ack shadowPlayer(PlayerShadowUpdateRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.playerId() == null) return Ack.fail("missing player id");
        if (request.remove()) {
            shadowPlayers.remove(request.playerId());
            preparedPlayers.remove(request.playerId());
            lastNaturalRegenAt.remove(request.playerId());
            lastFoodSequence.remove(request.playerId());
            lastFoodResponse.remove(request.playerId());
            return Ack.ok("shadow removed on Paper shard " + config.shardId);
        }
        if (request.snapshot() == null || authorityPlayers.containsKey(request.playerId())) {
            return Ack.ok("shadow ignored on Paper shard " + config.shardId);
        }
        touch(request.snapshot().pose().x(), request.snapshot().pose().z(), "player-shadow");
        shadowPlayers.put(request.playerId(), PlayerRecord.fromSnapshot(request.snapshot(), "shadow"));
        return Ack.ok("shadow updated on Paper shard " + config.shardId);
    }

    public Ack inputPlayer(PlayerInputFrame frame) {
        PaperNodeConfig config = config();
        if (frame == null || frame.playerId() == null) return Ack.fail("missing player id");
        PlayerRecord current = authorityPlayers.get(frame.playerId());
        if (current == null) return Ack.fail("player is not authoritative on Paper shard " + config.shardId);
        if (!current.alive()) return Ack.fail("player is dead on Paper shard " + config.shardId);
        long last = lastInputSequence.getOrDefault(frame.playerId(), 0L);
        if (frame.sequence() < last) return Ack.ok("stale input ignored by Paper shard " + config.shardId);
        touch(frame.pose().x(), frame.pose().z(), "player-input");
        lastInputSequence.put(frame.playerId(), frame.sequence());
        authorityPlayers.put(frame.playerId(), current.withInput(frame, config.shardId));
        return Ack.ok("input accepted by Paper shard " + config.shardId);
    }

    public PlayerDamageResponse damagePlayer(PlayerDamageRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.targetId() == null) return PlayerDamageResponse.fail("missing target player id");
        PlayerRecord current = authorityPlayers.get(request.targetId());
        if (current == null) return PlayerDamageResponse.fail("target player is not authoritative on Paper shard " + config.shardId);
        if (!current.alive()) return PlayerDamageResponse.ok("target already dead", current.snapshot(config.shardId), true, false, 0, 0, 0, 0);
        if (current.damageImmuneByGameMode()) return PlayerDamageResponse.ok("target game mode is damage immune", current.snapshot(config.shardId), false, false, 0, 0, 0, 0);

        long now = System.currentTimeMillis();
        long invulnerabilityMillis = Math.max(0L, request.invulnerabilityMillis());
        Long previousDamageAt = lastPlayerDamageAt.get(request.targetId());
        if (previousDamageAt != null && now - previousDamageAt < invulnerabilityMillis) {
            long remaining = invulnerabilityMillis - (now - previousDamageAt);
            return PlayerDamageResponse.ok("target invulnerable", current.snapshot(config.shardId), false, false, 0, 0, 0, remaining);
        }

        PlayerRecord updated = current.withDamage(request.damage(), bypassesArmor(request.reason()));
        authorityPlayers.put(request.targetId(), updated);
        queueRealBackendWrite(request.targetId(), new PendingRealBackendWrite(updated, false, true, false, false, false));
        lastPlayerDamageAt.put(request.targetId(), now);
        Knockback kb = knockback(request, updated.pose());
        return PlayerDamageResponse.ok("Paper player damage accepted", updated.snapshot(config.shardId), !updated.alive(), true,
                kb.x(), kb.y(), kb.z(), invulnerabilityMillis);
    }

    public PlayerRespawnResponse respawnPlayer(PlayerRespawnRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.playerId() == null) return PlayerRespawnResponse.fail("missing player id");
        PlayerRecord current = authorityPlayers.get(request.playerId());
        if (current == null) return PlayerRespawnResponse.fail("player is not authoritative on Paper shard " + config.shardId);
        if (request.respawnPose() != null) touch(request.respawnPose().x(), request.respawnPose().z(), "player-respawn");
        PlayerRecord updated = current.withRespawn(request, config.shardId);
        authorityPlayers.put(request.playerId(), updated);
        queueRealBackendWrite(request.playerId(), new PendingRealBackendWrite(updated, true, true, true, true, true));
        lastInputSequence.put(request.playerId(), updated.sequence());
        lastPlayerDamageAt.remove(request.playerId());
        lastNaturalRegenAt.put(request.playerId(), System.currentTimeMillis());
        lastFoodSequence.remove(request.playerId());
        lastFoodResponse.remove(request.playerId());
        shadowPlayers.remove(request.playerId());
        preparedPlayers.remove(request.playerId());
        return PlayerRespawnResponse.ok("player respawned on Paper shard " + config.shardId, updated.snapshot(config.shardId));
    }

    public boolean hasAuthority(UUID playerId) {
        return playerId != null && authorityPlayers.containsKey(playerId);
    }

    public boolean hasPreparedPlayer(UUID playerId) {
        return playerId != null && preparedPlayers.containsKey(playerId);
    }

    public void cancelPreparedPlayer(UUID playerId) {
        if (playerId == null) return;
        preparedPlayers.remove(playerId);
    }

    public PlayerFoodResponse consumeFood(PlayerFoodRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.playerId() == null) {
            return PlayerFoodResponse.fail("missing player id");
        }
        PlayerRecord current = authorityPlayers.get(request.playerId());
        if (current == null) {
            return PlayerFoodResponse.fail("player is not authoritative on Paper shard " + config.shardId);
        }

        long previousSequence = lastFoodSequence.getOrDefault(request.playerId(), Long.MIN_VALUE);
        if (request.sequence() == previousSequence) {
            PlayerFoodResponse previous = lastFoodResponse.get(request.playerId());
            if (previous != null) {
                return previous;
            }
        } else if (request.sequence() < previousSequence) {
            return PlayerFoodResponse.ok("stale food use ignored on Paper shard " + config.shardId,
                    current.snapshot(config.shardId), false);
        }

        PlayerFoodResponse response;
        if (!current.alive()) {
            response = PlayerFoodResponse.fail("player is dead on Paper shard " + config.shardId);
        } else if (current.damageImmuneByGameMode()) {
            response = PlayerFoodResponse.ok("food use ignored in " + current.gameMode() + " mode",
                    current.snapshot(config.shardId), false);
        } else if (current.food() >= 20 && !request.canAlwaysEat()) {
            response = PlayerFoodResponse.ok("food bar already full", current.snapshot(config.shardId), false);
        } else {
            PlayerRecord updated = current.withFood(request.nutrition(), request.saturationModifier());
            authorityPlayers.put(request.playerId(), updated);
            queueRealBackendWrite(request.playerId(), new PendingRealBackendWrite(updated, false, false, true, false, false));
            lastNaturalRegenAt.put(request.playerId(), System.currentTimeMillis());
            response = PlayerFoodResponse.ok("food consumed on Paper shard " + config.shardId,
                    updated.snapshot(config.shardId), true);
        }

        lastFoodSequence.put(request.playerId(), request.sequence());
        lastFoodResponse.put(request.playerId(), response);
        return response;
    }

    public void setRealBackendPlayerActive(UUID playerId, boolean active) {
        if (playerId == null) return;
        if (active) {
            realBackendPlayers.add(playerId);
        } else {
            realBackendPlayers.remove(playerId);
            pendingRealBackendWrites.remove(playerId);
        }
    }

    /**
     * Mirrors the genuine CraftPlayer into the semantic authority record used by existing routes.
     * This method is called by the Paper main-thread mirror task, so queued semantic writes are
     * applied to the CraftPlayer here rather than from the HTTP/control thread that accepted them.
     */
    public void syncRealBackendPlayer(Player player) {
        if (player == null || !player.isOnline() || !realBackendPlayers.contains(player.getUniqueId())) return;
        UUID playerId = player.getUniqueId();
        PendingRealBackendWrite pending = pendingRealBackendWrites.remove(playerId);
        if (pending != null) {
            applyRealBackendWrite(player, pending);
        }
        authorityPlayers.computeIfPresent(playerId, (ignored, current) ->
                current.withRealBackendPlayer(player, config().shardId));
    }

    private void queueRealBackendWrite(UUID playerId, PendingRealBackendWrite write) {
        if (playerId == null || write == null || !realBackendPlayers.contains(playerId)) return;
        pendingRealBackendWrites.merge(playerId, write, PendingRealBackendWrite::merge);
    }

    private void applyRealBackendWrite(Player player, PendingRealBackendWrite pending) {
        PlayerRecord record = pending.record();
        if (pending.teleport()) {
            Location current = player.getLocation();
            if (current.getWorld() != null) {
                player.teleport(new Location(current.getWorld(), record.pose().x(), record.pose().y(), record.pose().z(),
                        record.pose().yaw(), record.pose().pitch()));
            }
        }
        if (pending.gameMode()) {
            try {
                player.setGameMode(org.bukkit.GameMode.valueOf(record.gameMode().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                player.setGameMode(org.bukkit.GameMode.SURVIVAL);
            }
            player.setAllowFlight(record.allowFlying());
            player.setFlying(record.allowFlying() && record.flying());
        }
        if (pending.food()) {
            player.setFoodLevel(record.food());
            player.setSaturation(record.saturation());
        }
        if (pending.health()) {
            player.setAbsorptionAmount(record.absorption());
            double maxHealth = Math.max(1.0D, player.getMaxHealth());
            player.setHealth(Math.max(0.0D, Math.min(maxHealth, record.health())));
        }
        if (pending.experience()) {
            player.setLevel(record.experienceLevel());
            player.setExp(record.experienceProgress());
        }
    }

    /**
     * Applies the current ServerMesh survival-state model once per second. Health regeneration
     * is Paper-authoritative and intentionally conservative: one health point every four seconds
     * while food is at least 18, with saturation consumed before food.
     */
    public void tickSurvivalState(long nowMillis) {
        String shardId = config().shardId;
        for (Map.Entry<UUID, PlayerRecord> entry : authorityPlayers.entrySet()) {
            UUID playerId = entry.getKey();
            PlayerRecord current = entry.getValue();
            if (realBackendPlayers.contains(playerId)) {
                continue;
            }
            if (current == null || !current.alive() || !current.canNaturallyRegenerate()) {
                continue;
            }
            long previous = lastNaturalRegenAt.getOrDefault(playerId, 0L);
            if (nowMillis - previous < 4_000L) {
                continue;
            }
            PlayerRecord updated = current.withNaturalRegeneration();
            if (updated == current) {
                continue;
            }
            if (authorityPlayers.replace(playerId, current, updated)) {
                lastNaturalRegenAt.put(playerId, nowMillis);
                System.out.printf("[paper-adapter] natural regeneration player=%s shard=%s health=%.1f food=%d saturation=%.2f%n",
                        updated.username(), shardId, updated.health(), updated.food(), updated.saturation());
            }
        }
    }


    private static boolean bypassesArmor(String reason) {
        if (reason == null) return false;
        String normalized = reason.trim().toLowerCase(Locale.ROOT);
        return normalized.equals("fall") || normalized.equals("fall-damage");
    }

    private Ack validatePlayerAuthorityRequest(PlayerAuthorityRequest request, boolean requireTargetOwnership) {
        PaperNodeConfig config = config();
        if (request == null) return Ack.fail("missing request");
        if (request.playerId() == null) return Ack.fail("missing player id");
        if (request.snapshot() == null) return Ack.fail("missing player snapshot");
        if (request.targetShardId() != null && !request.targetShardId().isBlank() && !config.shardId.equals(request.targetShardId())) {
            // Gateway route ids and Paper adapter shard ids should normally match. During migration from
            // the old demo names (west/east) to real Paper names (overworld-main-west, etc.), allow the
            // request only if this Paper node actually owns the snapshot position. That avoids false
            // "wrong target shard" rejects while still failing closed for misrouted/out-of-bounds handoffs.
            if (requireTargetOwnership && !config.ownsBlockStrict(request.snapshot().pose().x(), request.snapshot().pose().z())) {
                return Ack.fail("wrong target shard. request=" + request.targetShardId() + " node=" + config.shardId);
            }
        }
        if (requireTargetOwnership && !config.ownsBlockStrict(request.snapshot().pose().x(), request.snapshot().pose().z())) {
            return Ack.fail("player position outside Paper shard bounds: " + request.snapshot().pose().x() + "," + request.snapshot().pose().z());
        }
        return Ack.ok("valid");
    }

    private List<MeshPlayerSnapshot> snapshots(Map<UUID, PlayerRecord> records) {
        String shardId = config().shardId;
        return records.values().stream().map(record -> record.snapshot(shardId)).toList();
    }

    private PaperNodeConfig config() { return configSupplier.get(); }

    private void touch(double x, double z, String reason) {
        if (chunkToucher != null) chunkToucher.accept(new ChunkTouch(x, z, reason));
    }

    public record ChunkTouch(double x, double z, String reason) {}
    private record Knockback(double x, double y, double z) {}

    private static double distanceSq(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx;
        double dy = ay - by;
        double dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }

    private static Knockback knockback(PlayerDamageRequest request, PlayerPose targetPose) {
        double dx = targetPose.x() - request.attackerX();
        double dz = targetPose.z() - request.attackerZ();
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.0001D) {
            dx = 0.0D;
            dz = 1.0D;
            len = 1.0D;
        }
        double horizontal = Math.max(0.0D, request.knockbackHorizontal());
        return new Knockback(dx / len * horizontal, Math.max(0.0D, request.knockbackVertical()), dz / len * horizontal);
    }

    private record PendingRealBackendWrite(PlayerRecord record,
                                           boolean teleport,
                                           boolean health,
                                           boolean food,
                                           boolean gameMode,
                                           boolean experience) {
        PendingRealBackendWrite merge(PendingRealBackendWrite newer) {
            return new PendingRealBackendWrite(
                    newer.record(),
                    teleport || newer.teleport(),
                    health || newer.health(),
                    food || newer.food(),
                    gameMode || newer.gameMode(),
                    experience || newer.experience()
            );
        }
    }

    private record PlayerRecord(
            UUID playerId,
            String username,
            long sequence,
            String dimension,
            PlayerPose pose,
            boolean onGround,
            String authorityShardId,
            double health,
            double maxHealth,
            int food,
            float saturation,
            double absorption,
            double armorPoints,
            double armorToughness,
            String gameMode,
            boolean allowFlying,
            boolean flying,
            int experienceLevel,
            float experienceProgress,
            boolean alive,
            long updatedAtMillis,
            String state
    ) {
        static PlayerRecord fromSnapshot(PlayerSnapshot snapshot, String state) {
            String username = snapshot.username() == null || snapshot.username().isBlank() ? snapshot.playerId().toString() : snapshot.username();
            double health = clampHealth(snapshot.health(), snapshot.maxHealth());
            return new PlayerRecord(snapshot.playerId(), username, snapshot.sequence(), snapshot.dimension(), snapshot.pose(), snapshot.onGround(), snapshot.authorityShardId(),
                    health, clampMaxHealth(snapshot.maxHealth()), clampFood(snapshot.food()), clampFloat(snapshot.saturation(), 0.0F, 20.0F),
                    clampNonNegative(snapshot.absorption()), clampNonNegative(snapshot.armorPoints()), clampNonNegative(snapshot.armorToughness()),
                    normalizeGameMode(snapshot.gameMode()), snapshot.allowFlying(), snapshot.flying(), Math.max(0, snapshot.experienceLevel()),
                    clampFloat(snapshot.experienceProgress(), 0.0F, 1.0F), snapshot.alive() && health > 0.0D, System.currentTimeMillis(), state);
        }

        PlayerRecord mergeSnapshot(PlayerSnapshot snapshot, String nextState, boolean allowHealthReplace) {
            PlayerRecord from = fromSnapshot(snapshot, nextState);
            if (allowHealthReplace) return from;
            return new PlayerRecord(playerId, from.username, from.sequence, from.dimension, from.pose, from.onGround, from.authorityShardId,
                    health, from.maxHealth, from.food, from.saturation, absorption, from.armorPoints, from.armorToughness,
                    from.gameMode, from.allowFlying, from.flying, from.experienceLevel, from.experienceProgress,
                    alive, System.currentTimeMillis(), nextState);
        }

        PlayerRecord withInput(PlayerInputFrame frame, String authorityShardId) {
            PlayerRecord fromFrame = frame.snapshot() == null ? null : fromSnapshot(frame.snapshot(), state);
            return new PlayerRecord(playerId, username, frame.sequence(), frame.dimension(), frame.pose(), frame.onGround(), authorityShardId,
                    health,
                    fromFrame == null ? maxHealth : fromFrame.maxHealth,
                    food,
                    saturation,
                    absorption,
                    fromFrame == null ? armorPoints : fromFrame.armorPoints,
                    fromFrame == null ? armorToughness : fromFrame.armorToughness,
                    fromFrame == null ? gameMode : fromFrame.gameMode,
                    fromFrame == null ? allowFlying : fromFrame.allowFlying,
                    fromFrame == null ? flying : fromFrame.flying,
                    fromFrame == null ? experienceLevel : fromFrame.experienceLevel,
                    fromFrame == null ? experienceProgress : fromFrame.experienceProgress,
                    alive, System.currentTimeMillis(), state);
        }

        PlayerRecord withRealBackendPlayer(Player player, String shardId) {
            Location location = player.getLocation();
            double currentMaxHealth = clampMaxHealth(player.getMaxHealth());
            double currentHealth = clampHealth(player.getHealth(), currentMaxHealth);
            String currentGameMode = normalizeGameMode(player.getGameMode().name());
            return new PlayerRecord(
                    playerId,
                    player.getName(),
                    sequence,
                    dimension,
                    new PlayerPose(location.getX(), location.getY(), location.getZ(), location.getYaw(), location.getPitch()),
                    player.isOnGround(),
                    shardId,
                    currentHealth,
                    currentMaxHealth,
                    clampFood(player.getFoodLevel()),
                    clampFloat(player.getSaturation(), 0.0F, 20.0F),
                    clampNonNegative(player.getAbsorptionAmount()),
                    armorPoints,
                    armorToughness,
                    currentGameMode,
                    player.getAllowFlight(),
                    player.isFlying(),
                    Math.max(0, player.getLevel()),
                    clampFloat(player.getExp(), 0.0F, 1.0F),
                    !player.isDead() && currentHealth > 0.0D,
                    System.currentTimeMillis(),
                    "authority-real-paper-player"
            );
        }

        PlayerRecord withState(String nextState) {
            return new PlayerRecord(playerId, username, sequence, dimension, pose, onGround, authorityShardId, health, maxHealth, food, saturation,
                    absorption, armorPoints, armorToughness, gameMode, allowFlying, flying, experienceLevel, experienceProgress, alive, System.currentTimeMillis(), nextState);
        }

        PlayerRecord withDamage(double rawDamage, boolean bypassArmor) {
            if (!alive || damageImmuneByGameMode()) return this;
            double raw = Math.max(0.0D, rawDamage);
            double damage = bypassArmor ? raw : armorReducedDamage(raw, armorPoints, armorToughness);
            double nextAbsorption = Math.max(0.0D, absorption - damage);
            double remaining = Math.max(0.0D, damage - absorption);
            double nextHealth = clampHealth(health - remaining, maxHealth);
            boolean nextAlive = nextHealth > 0.0D;
            return new PlayerRecord(playerId, username, sequence, dimension, pose, onGround, authorityShardId, nextHealth, maxHealth, food, saturation,
                    nextAbsorption, armorPoints, armorToughness, gameMode, allowFlying, flying, experienceLevel, experienceProgress,
                    nextAlive, System.currentTimeMillis(), nextAlive ? state : "dead");
        }

        PlayerRecord withFood(int nutrition, float saturationModifier) {
            int safeNutrition = Math.max(0, nutrition);
            float safeModifier = clampFloat(saturationModifier, 0.0F, 20.0F);
            int nextFood = clampFood(food + safeNutrition);
            float gainedSaturation = safeNutrition * safeModifier * 2.0F;
            float nextSaturation = clampFloat(saturation + gainedSaturation, 0.0F, nextFood);
            return new PlayerRecord(playerId, username, sequence + 1L, dimension, pose, onGround, authorityShardId,
                    health, maxHealth, nextFood, nextSaturation, absorption, armorPoints, armorToughness,
                    gameMode, allowFlying, flying, experienceLevel, experienceProgress, alive,
                    System.currentTimeMillis(), "authority-food-consumed");
        }

        boolean canNaturallyRegenerate() {
            return ("survival".equals(gameMode) || "adventure".equals(gameMode))
                    && food >= 18 && health > 0.0D && health < maxHealth;
        }

        PlayerRecord withNaturalRegeneration() {
            if (!canNaturallyRegenerate()) {
                return this;
            }
            double nextHealth = clampHealth(health + 1.0D, maxHealth);
            float nextSaturation = saturation;
            int nextFood = food;
            if (nextSaturation >= 1.0F) {
                nextSaturation = Math.max(0.0F, nextSaturation - 1.0F);
            } else {
                nextSaturation = 0.0F;
                nextFood = clampFood(nextFood - 1);
            }
            return new PlayerRecord(playerId, username, sequence + 1L, dimension, pose, onGround, authorityShardId,
                    nextHealth, maxHealth, nextFood, nextSaturation, absorption, armorPoints, armorToughness,
                    gameMode, allowFlying, flying, experienceLevel, experienceProgress, alive,
                    System.currentTimeMillis(), "authority-natural-regeneration");
        }

        PlayerRecord withRespawn(PlayerRespawnRequest request, String authorityShardId) {
            double nextMaxHealth = clampMaxHealth(request.maxHealth());
            double nextHealth = clampHealth(request.health(), nextMaxHealth);
            if (nextHealth <= 0.0D) nextHealth = nextMaxHealth;
            int nextFood = clampFood(request.food());
            PlayerPose nextPose = request.respawnPose() == null ? pose : request.respawnPose();
            long nextSequence = Math.max(sequence + 1L, request.sequence());
            String nextMode = request.gameMode() == null || request.gameMode().isBlank() ? gameMode : normalizeGameMode(request.gameMode());
            return new PlayerRecord(playerId, username, nextSequence, MeshDimension.normalize(request.dimension()), nextPose, true, authorityShardId, nextHealth, nextMaxHealth, nextFood,
                    clampFloat(request.saturation(), 0.0F, 20.0F), clampNonNegative(request.absorption()), armorPoints, armorToughness,
                    nextMode, request.allowFlying(), request.flying(), experienceLevel, experienceProgress, true, System.currentTimeMillis(), "authority-respawned");
        }

        boolean damageImmuneByGameMode() {
            return "creative".equals(gameMode) || "spectator".equals(gameMode);
        }

        MeshPlayerSnapshot snapshot(String storedOnShardId) {
            return new MeshPlayerSnapshot(playerId, username, sequence, dimension, pose, onGround, authorityShardId, storedOnShardId, state,
                    health, maxHealth, food, saturation, absorption, armorPoints, armorToughness, gameMode, allowFlying, flying,
                    experienceLevel, experienceProgress, alive, updatedAtMillis);
        }

        private static double armorReducedDamage(double damage, double armor, double toughness) {
            if (damage <= 0.0D || armor <= 0.0D) return damage;
            double defense = Math.min(20.0D, Math.max(armor / 5.0D, armor - damage / (2.0D + toughness / 4.0D)));
            return damage * (1.0D - defense / 25.0D);
        }

        private static String normalizeGameMode(String value) {
            if (value == null || value.isBlank()) return "survival";
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            if (normalized.startsWith("minecraft:")) normalized = normalized.substring("minecraft:".length());
            return switch (normalized) {
                case "creative", "spectator", "adventure" -> normalized;
                default -> "survival";
            };
        }

        private static double clampMaxHealth(double value) {
            if (Double.isNaN(value) || Double.isInfinite(value) || value <= 0.0D) return 20.0D;
            return Math.max(1.0D, Math.min(1024.0D, value));
        }

        private static double clampHealth(double value, double maxHealth) {
            if (Double.isNaN(value) || Double.isInfinite(value)) return clampMaxHealth(maxHealth);
            return Math.max(0.0D, Math.min(clampMaxHealth(maxHealth), value));
        }

        private static int clampFood(int value) { return Math.max(0, Math.min(20, value)); }
        private static double clampNonNegative(double value) { return Double.isNaN(value) || Double.isInfinite(value) ? 0.0D : Math.max(0.0D, value); }
        private static float clampFloat(float value, float min, float max) {
            if (Float.isNaN(value) || Float.isInfinite(value)) return min;
            return Math.max(min, Math.min(max, value));
        }
    }
}
