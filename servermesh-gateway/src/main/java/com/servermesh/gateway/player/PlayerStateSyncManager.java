package com.servermesh.gateway.player;

import com.servermesh.common.player.MeshPlayerSnapshot;
import com.servermesh.common.player.PlayerPose;
import com.servermesh.common.player.PlayerRespawnRequest;
import com.servermesh.common.player.PlayerRespawnResponse;
import com.servermesh.common.player.PlayerStreamRequest;
import com.servermesh.common.player.PlayerStreamResponse;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.backend.BackendPlayerSessionManager;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Applies shard-owned gameplay state back onto the real gateway player sessions.
 *
 * Player movement still enters through the gateway, but this manager proves the
 * authority shard owns mutable gameplay state such as health/food/alive. The
 * gateway periodically asks the authority shard for the player's semantic state
 * and mirrors that state back to the connected Minecraft client.
 */
public final class PlayerStateSyncManager implements AutoCloseable {
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final AuthorityRouter authorityRouter;
    private final BackendPlayerSessionManager backendPlayers;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "servermesh-player-state-sync");
        thread.setDaemon(true);
        return thread;
    });
    private final java.util.Map<UUID, Boolean> lastAliveByPlayer = new ConcurrentHashMap<>();
    private final java.util.Map<UUID, Boolean> pendingRespawnByPlayer = new ConcurrentHashMap<>();
    private final AtomicLong respawnSequence = new AtomicLong(10_000L);

    public PlayerStateSyncManager(GatewayConfig config,
                           RegionDirectory directory,
                           MeshNodeClient shardClient,
                           ShardHealthMonitor healthMonitor,
                           AuthorityRouter authorityRouter,
                           BackendPlayerSessionManager backendPlayers) {
        this.config = Objects.requireNonNull(config, "config");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.authorityRouter = Objects.requireNonNull(authorityRouter, "authorityRouter");
        this.backendPlayers = backendPlayers;
    }

    public void start() {
        if (!config.playerStateSyncEnabled) {
            return;
        }
        long interval = Math.max(100L, config.playerStateSyncIntervalMillis);
        scheduler.scheduleWithFixedDelay(this::safePoll, 1000L, interval, TimeUnit.MILLISECONDS);
    }

    public void playerLeft(Player player) {
        lastAliveByPlayer.remove(player.getUuid());
        pendingRespawnByPlayer.remove(player.getUuid());
    }

    public boolean isKnownDead(Player player) {
        if (!config.freezeDeadPlayersUntilRespawn || player == null) {
            return false;
        }
        if (backendPlayers != null && backendPlayers.hasPaperLifecycleAuthority(player.getUuid())) {
            // The live CraftPlayer and its native death screen own this state.
            // A stale simulation-era lastAlive flag must never freeze a player
            // after the public connection has already completed Paper respawn.
            return false;
        }
        return Boolean.FALSE.equals(lastAliveByPlayer.get(player.getUuid())) || player.getHealth() <= 0.0F;
    }

    public void paperLifecycleRespawned(Player player) {
        if (player == null) return;
        lastAliveByPlayer.put(player.getUuid(), true);
        pendingRespawnByPlayer.remove(player.getUuid());
        if (player.isOnline()) player.sendActionBar(Component.empty());
    }

    public boolean isRespawnPending(Player player) {
        return player != null && Boolean.TRUE.equals(pendingRespawnByPlayer.get(player.getUuid()));
    }

    public String deadReason(Player player) {
        if (isRespawnPending(player)) {
            return "ServerMesh player respawn pending...";
        }
        return "ServerMesh player dead: respawn to continue";
    }

    public void handleRespawn(Player player, Pos respawnPosition) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUuid();
        if (Boolean.TRUE.equals(pendingRespawnByPlayer.put(playerId, true))) {
            player.sendActionBar(Component.text("ServerMesh respawn already pending"));
            return;
        }
        String authorityShardId = authorityRouter.authorityShardId(playerId);
        if (authorityShardId == null || authorityShardId.isBlank()) {
            pendingRespawnByPlayer.remove(playerId);
            player.sendMessage(Component.text("ServerMesh respawn failed: no authority shard"));
            return;
        }
        if (!healthMonitor.isOnline(authorityShardId)) {
            pendingRespawnByPlayer.remove(playerId);
            player.sendMessage(Component.text("ServerMesh respawn failed: authority shard "
                    + authorityShardId + " is " + healthMonitor.stateName(authorityShardId)));
            return;
        }
        Optional<ShardRoute> route = directory.byId(authorityShardId);
        if (route.isEmpty()) {
            pendingRespawnByPlayer.remove(playerId);
            player.sendMessage(Component.text("ServerMesh respawn failed: missing shard route " + authorityShardId));
            return;
        }

        Pos pos = respawnPosition == null ? player.getRespawnPoint() : respawnPosition;
        String gameMode = GatewayPlayerSnapshots.gameModeKey(player);
        PlayerRespawnRequest request = new PlayerRespawnRequest(
                playerId,
                player.getUsername(),
                respawnSequence.incrementAndGet(),
                new PlayerPose(pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch()),
                config.playerRespawnHealth,
                Math.max(20.0D, config.playerRespawnHealth),
                config.playerRespawnFood,
                5.0F,
                0.0D,
                gameMode,
                GatewayPlayerSnapshots.shouldAllowFlying(gameMode, player),
                false,
                "client-respawn"
        );

        scheduler.execute(() -> {
            try {
                PlayerRespawnResponse response = shardClient.respawnPlayer(route.get(), request);
                if (!response.ok()) {
                    MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                        pendingRespawnByPlayer.remove(playerId);
                        if (player.isOnline()) {
                            player.sendMessage(Component.text("ServerMesh respawn rejected by "
                                    + route.get().shardId() + ": " + response.message()));
                        }
                    });
                    return;
                }
                MeshPlayerSnapshot snapshot = response.snapshot();
                if (snapshot != null) {
                    applyAuthoritativeState(player, snapshot, "respawn");
                    MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                        pendingRespawnByPlayer.remove(playerId);
                        if (!player.isOnline()) {
                            return;
                        }
                        Pos appliedRespawn = new Pos(snapshot.pose().x(), snapshot.pose().y(), snapshot.pose().z(), snapshot.pose().yaw(), snapshot.pose().pitch());
                        player.teleport(appliedRespawn);
                        lastAliveByPlayer.put(playerId, true);
                        authorityRouter.playerMoved(player, appliedRespawn, true);
                        player.sendMessage(Component.text("ServerMesh respawned via " + route.get().shardId()
                                + " | hp=" + String.format("%.1f", snapshot.health())));
                    });
                } else {
                    MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                        pendingRespawnByPlayer.remove(playerId);
                        if (player.isOnline()) {
                            player.sendMessage(Component.text("ServerMesh respawn returned no snapshot from " + route.get().shardId()));
                        }
                    });
                }
            } catch (Exception e) {
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                    pendingRespawnByPlayer.remove(playerId);
                    if (player.isOnline()) {
                        player.sendMessage(Component.text("ServerMesh respawn failed through "
                                + route.get().shardId() + ": " + e.getMessage()));
                    }
                });
            }
        });
    }

    public void applyAuthoritativeState(Player player, MeshPlayerSnapshot snapshot, String reason) {
        if (player == null || snapshot == null || !player.isOnline()) {
            return;
        }
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!player.isOnline()) {
                return;
            }
            double health = clampHealth(snapshot.health());
            int food = clampFood(snapshot.food());
            float saturation = clampSaturation(snapshot.saturation(), food);
            boolean alive = snapshot.alive() && health > 0.0D;

            GatewayPlayerSnapshots.applyGameMode(player, snapshot.gameMode(), snapshot.allowFlying(), snapshot.flying());

            if (alive) {
                if (player.getHealth() <= 0.0F) {
                    player.setHealth((float) Math.max(1.0D, health));
                } else if (Math.abs(player.getHealth() - health) > 0.01D) {
                    player.setHealth((float) health);
                }
            } else {
                if (player.getHealth() > 0.0F) {
                    player.setHealth(0.0F);
                }
            }

            if (player.getFood() != food) {
                player.setFood(food);
            }
            if (Math.abs(player.getFoodSaturation() - saturation) > 0.01F) {
                player.setFoodSaturation(saturation);
            }

            Boolean previousAlive = lastAliveByPlayer.put(player.getUuid(), alive);
            if (alive) {
                pendingRespawnByPlayer.remove(player.getUuid());
            }
            if (previousAlive == null || previousAlive.booleanValue() != alive) {
                player.sendMessage(Component.text("ServerMesh player state: "
                        + (alive ? "alive" : "dead")
                        + " | hp=" + String.format("%.1f", health)
                        + " | food=" + food
                        + " | from=" + snapshot.authorityShardId()
                        + " | " + reason));
            }
        });
    }

    private void safePoll() {
        try {
            poll();
        } catch (Throwable t) {
            System.err.printf("[gateway] player state sync failed: %s%n", t.getMessage());
        }
    }

    private void poll() {
        for (Player player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            if (!player.isOnline()) continue;
            if (backendPlayers != null && backendPlayers.isVerified(player.getUuid())) {
                // A real Paper player is the live source of truth; its protocol packets are
                // applied directly and the Paper adapter mirrors them into semantic authority.
                continue;
            }
            String authorityShardId = authorityRouter.authorityShardId(player.getUuid());
            if (authorityShardId == null || authorityShardId.isBlank() || !healthMonitor.isOnline(authorityShardId)) {
                continue;
            }
            Optional<ShardRoute> route = directory.byId(authorityShardId);
            if (route.isEmpty()) {
                continue;
            }
            try {
                PlayerStreamResponse response = shardClient.playersNear(route.get(), new PlayerStreamRequest(
                        player.getPosition().x(),
                        player.getPosition().y(),
                        player.getPosition().z(),
                        Math.max(4.0D, config.playerStateSyncQueryRadiusBlocks),
                        false
                ));
                if (response.players() == null) continue;
                for (MeshPlayerSnapshot snapshot : response.players()) {
                    if (snapshot != null && player.getUuid().equals(snapshot.playerId())) {
                        applyAuthoritativeState(player, snapshot, "periodic-sync");
                        break;
                    }
                }
            } catch (Exception e) {
                System.err.printf("[gateway] player state sync poll failed for %s on %s: %s%n",
                        player.getUsername(), authorityShardId, e.getMessage());
            }
        }
    }

    private static double clampHealth(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return 20.0D;
        return Math.max(0.0D, Math.min(20.0D, value));
    }

    private static float clampSaturation(float value, int food) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            return 0.0F;
        }
        return Math.max(0.0F, Math.min(Math.max(0, food), value));
    }

    private static int clampFood(int value) {
        return Math.max(0, Math.min(20, value));
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}