package com.servermesh.gateway.player;

import com.servermesh.common.player.MeshPlayerSnapshot;
import com.servermesh.common.player.PlayerStreamRequest;
import com.servermesh.common.player.PlayerStreamResponse;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.InstanceContainer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Mesh-controlled visibility for real gateway-connected players.
 *
 * Minestom would normally show every player in the same InstanceContainer to every other player.
 * That is useful for a normal server, but it bypasses the mesh model. This manager asks shard
 * nodes for nearby semantic player snapshots and uses those snapshots to decide which real
 * Minecraft player entities should be visible to each viewer.
 */
public final class PlayerVisibilityManager implements AutoCloseable {
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final InstanceContainer instance;
    private final PlayerDimensionManager playerDimensions;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "servermesh-player-visibility");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * viewer UUID -> target player UUID -> latest mesh visibility contribution.
     *
     * The authorityShardId is intentionally stored here. A target can still be present as
     * a stale shadow copy on a neighboring live shard after its authority shard has died.
     * Without remembering the authority shard, that stale shadow can keep the real
     * gateway player visible even though the owning shard is offline.
     */
    private record VisibilityRecord(long lastSeenMillis, String sourceShardId, String authorityShardId) {}

    private final Map<UUID, Map<UUID, VisibilityRecord>> lastSeenTargetsByViewer = new ConcurrentHashMap<>();
    private volatile Map<UUID, Set<UUID>> visibleTargetsByViewer = Map.of();

    public PlayerVisibilityManager(GatewayConfig config,
                            RegionDirectory directory,
                            MeshNodeClient shardClient,
                            ShardHealthMonitor healthMonitor,
                            InstanceContainer instance,
                            PlayerDimensionManager playerDimensions) {
        this.config = Objects.requireNonNull(config, "config");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.instance = Objects.requireNonNull(instance, "instance");
        this.playerDimensions = playerDimensions == null ? new PlayerDimensionManager(config) : playerDimensions;
    }

    public void start() {
        if (!config.playerVisibilityEnabled) {
            return;
        }
        long interval = Math.max(50L, config.playerVisibilityIntervalMillis);
        scheduler.scheduleWithFixedDelay(this::safePoll, 500L, interval, TimeUnit.MILLISECONDS);
    }

    public void playerJoined(Player player) {
        if (!config.playerVisibilityEnabled) {
            return;
        }
        // Hide-by-default until the first shard-backed visibility poll proves who should be visible.
        instance.scheduleNextTick(ignored -> refreshViewableRules());
    }


    public void onShardUnavailable(String shardId) {
        for (Map<UUID, VisibilityRecord> targets : lastSeenTargetsByViewer.values()) {
            targets.entrySet().removeIf(entry -> {
                VisibilityRecord record = entry.getValue();
                if (record == null) return true;
                return shardId.equals(record.sourceShardId()) || shardId.equals(record.authorityShardId());
            });
        }
        rebuildVisibleTargets(System.currentTimeMillis());
        instance.scheduleNextTick(ignored -> refreshViewableRules());
    }

    public void refreshNow() {
        rebuildVisibleTargets(System.currentTimeMillis());
        instance.scheduleNextTick(ignored -> refreshViewableRules());
    }

    public void playerLeft(Player player) {
        UUID playerId = player.getUuid();
        lastSeenTargetsByViewer.remove(playerId);
        lastSeenTargetsByViewer.values().forEach(map -> map.remove(playerId));
        rebuildVisibleTargets(System.currentTimeMillis());
        instance.scheduleNextTick(ignored -> refreshViewableRules());
    }

    private void safePoll() {
        try {
            poll();
        } catch (Throwable t) {
            System.err.printf("[gateway] player visibility poll failed: %s%n", t.getMessage());
        }
    }

    private void poll() {
        long now = System.currentTimeMillis();
        List<Player> onlinePlayers = new ArrayList<>(MinecraftServer.getConnectionManager().getOnlinePlayers());
        Map<UUID, Player> onlineByUuid = new HashMap<>();
        for (Player player : onlinePlayers) {
            if (player.isOnline()) {
                onlineByUuid.put(player.getUuid(), player);
            }
        }

        for (Player viewer : onlinePlayers) {
            if (!viewer.isOnline()) continue;
            UUID viewerId = viewer.getUuid();
            Pos pos = viewer.getPosition();
            Map<UUID, VisibilityRecord> lastSeen = lastSeenTargetsByViewer.computeIfAbsent(viewerId, ignored -> new ConcurrentHashMap<>());

            String dimension = playerDimensions.dimension(viewer);
            for (ShardRoute shard : directory.shards(dimension)) {
                if (!healthMonitor.isOnline(shard.shardId())) {
                    continue;
                }
                try {
                    PlayerStreamResponse response = shardClient.playersNear(shard, new PlayerStreamRequest(
                            dimension,
                            pos.x(),
                            pos.y(),
                            pos.z(),
                            config.playerVisibilityRadiusBlocks,
                            config.playerVisibilityIncludeShadows
                    ));
                    for (MeshPlayerSnapshot snapshot : response.players()) {
                        UUID targetId = snapshot.playerId();
                        if (targetId == null || targetId.equals(viewerId)) {
                            continue;
                        }
                        if (!onlineByUuid.containsKey(targetId)) {
                            continue;
                        }
                        if (!dimension.equals(snapshot.dimension())) {
                            continue;
                        }
                        String authorityShardId = snapshot.authorityShardId();
                        if (authorityShardId != null && !authorityShardId.isBlank() && !healthMonitor.isOnline(authorityShardId)) {
                            // The snapshot is only a stale shadow of a player whose real authority shard is down.
                            continue;
                        }
                        lastSeen.put(targetId, new VisibilityRecord(now, response.shardId(), authorityShardId));
                    }
                } catch (Exception e) {
                    System.err.printf("[gateway] %s /players/near failed for viewer %s: %s%n",
                            shard.shardId(), viewer.getUsername(), e.getMessage());
                }
            }
        }

        // Drop viewers/targets that are no longer online.
        lastSeenTargetsByViewer.keySet().removeIf(viewerId -> !onlineByUuid.containsKey(viewerId));
        for (Map<UUID, VisibilityRecord> targets : lastSeenTargetsByViewer.values()) {
            targets.keySet().removeIf(targetId -> !onlineByUuid.containsKey(targetId));
        }

        rebuildVisibleTargets(now);
        instance.scheduleNextTick(ignored -> refreshViewableRules());
    }

    private void rebuildVisibleTargets(long now) {
        long grace = Math.max(0L, config.playerVisibilityMissingGraceMillis);
        Map<UUID, Set<UUID>> rebuilt = new ConcurrentHashMap<>();

        for (Map.Entry<UUID, Map<UUID, VisibilityRecord>> viewerEntry : lastSeenTargetsByViewer.entrySet()) {
            UUID viewerId = viewerEntry.getKey();
            Set<UUID> visible = new HashSet<>();
            Map<UUID, VisibilityRecord> targets = viewerEntry.getValue();
            targets.entrySet().removeIf(entry -> shouldDropVisibilityRecord(now, grace, entry.getValue()));
            visible.addAll(targets.keySet());
            rebuilt.put(viewerId, Set.copyOf(visible));
        }

        visibleTargetsByViewer = Map.copyOf(rebuilt);
    }

    private boolean shouldDropVisibilityRecord(long now, long grace, VisibilityRecord record) {
        if (record == null) {
            return true;
        }
        if (now - record.lastSeenMillis() > grace) {
            return true;
        }
        if (record.sourceShardId() != null && !record.sourceShardId().isBlank() && !healthMonitor.isOnline(record.sourceShardId())) {
            return true;
        }
        if (record.authorityShardId() != null && !record.authorityShardId().isBlank() && !healthMonitor.isOnline(record.authorityShardId())) {
            return true;
        }
        return false;
    }

    private void refreshViewableRules() {
        if (!config.playerVisibilityEnabled) {
            return;
        }
        for (Player target : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            if (!target.isOnline()) continue;
            target.setAutoViewable(true);
            UUID targetId = target.getUuid();
            target.updateViewableRule(viewer -> {
                if (viewer == null) return false;
                if (viewer.getUuid().equals(targetId)) return true;
                if (!playerDimensions.dimension(viewer).equals(playerDimensions.dimension(target))) return false;
                return canViewerSeeTarget(viewer.getUuid(), targetId);
            });
        }
    }

    private boolean canViewerSeeTarget(UUID viewerId, UUID targetId) {
        return visibleTargetsByViewer.getOrDefault(viewerId, Set.of()).contains(targetId);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }
}