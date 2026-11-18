package com.servermesh.gateway.lifecycle;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.block.BlockEntityStore;
import com.servermesh.gateway.chunk.ChunkSnapshotApplier;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.node.PersistentNodeRegistry;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.gateway.world.GatewayDimensionInstances;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.network.packet.server.play.ChunkBatchFinishedPacket;
import net.minestom.server.network.packet.server.play.ChunkBatchStartPacket;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Tracks shard availability and refreshes client-side visibility when a shard goes away or returns.
 *
 * Important prototype rule:
 * - OFFLINE and RECOVERING shards are unavailable for movement/authority.
 * - We intentionally do NOT send UnloadChunkPacket for visible shard-failure refreshes anymore.
 *   Unloading active client chunks made the vanilla client rebuild neighboring meshes in odd ways, so
 *   the west shard could look partially texture-unloaded when the east shard died. Instead, the gateway
 *   keeps the chunk columns loaded and replaces the dead shard's chunks with explicit empty chunk data.
 * - When a shard returns, the same active chunk columns are rewritten with fresh semantic shard data and
 *   full chunk packets are resent. This keeps Minestom's view tracker and the client's chunk map in sync.
 */
public final class ShardHealthMonitor implements AutoCloseable {
    public interface Listener {
        void shardBecameUnavailable(ShardRoute shard, String stateName);
        void shardBecameOnline(ShardRoute shard, boolean initial);
    }

    private enum State {
        UNKNOWN,
        ONLINE,
        RECOVERING,
        OFFLINE
    }

    private record ChunkPos(int x, int z) {}

    @FunctionalInterface
    public interface ProtectedChunkPredicate {
        boolean isProtected(String shardId, String dimension, int chunkX, int chunkZ);
    }

    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final PersistentNodeRegistry persistentRegistry;
    private final WorldProfileGuard worldProfileGuard;
    private final Map<String, ShardRoute> routesByShardId = new ConcurrentHashMap<>();
    private final Map<String, String> reportedProfileRejects = new ConcurrentHashMap<>();
    private final GatewayDimensionInstances instances;
    private final PlayerDimensionManager playerDimensions;
    private final BlockEntityStore blockEntityStore;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "servermesh-shard-health");
        thread.setDaemon(true);
        return thread;
    });
    private static final int MAX_PENDING_CHUNK_REPAIRS = 512;
    private final ScheduledExecutorService chunkRepairScheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread thread = new Thread(r, "servermesh-failed-chunk-repair");
        thread.setDaemon(true);
        return thread;
    });
    private final Set<String> pendingChunkRepairs = ConcurrentHashMap.newKeySet();
    private final Map<String, State> stateByShard = new ConcurrentHashMap<>();
    private final Map<String, Integer> consecutiveHealthFailures = new ConcurrentHashMap<>();
    private final Map<String, Integer> consecutiveHealthSuccesses = new ConcurrentHashMap<>();
    private final Map<String, Long> lastHealthProbeCompletedMillis = new ConcurrentHashMap<>();
    private volatile ProtectedChunkPredicate protectedChunkPredicate = (shardId, dimension, chunkX, chunkZ) -> false;
    private final Set<String> offlineLogThrottle = ConcurrentHashMap.newKeySet();
    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    public ShardHealthMonitor(GatewayConfig config,
                              RegionDirectory directory,
                              MeshNodeClient shardClient,
                              PersistentNodeRegistry persistentRegistry,
                              InstanceContainer instance,
                              BlockEntityStore blockEntityStore) {
        this(config, directory, shardClient, persistentRegistry,
                GatewayDimensionInstances.single(instance, config), null, blockEntityStore);
    }

    public ShardHealthMonitor(GatewayConfig config,
                              RegionDirectory directory,
                              MeshNodeClient shardClient,
                              PersistentNodeRegistry persistentRegistry,
                              GatewayDimensionInstances instances,
                              PlayerDimensionManager playerDimensions,
                              BlockEntityStore blockEntityStore) {
        this.config = Objects.requireNonNull(config, "config");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.persistentRegistry = persistentRegistry;
        this.worldProfileGuard = new WorldProfileGuard(config.worldProfile, persistentRegistry,
                net.minestom.server.MinecraftServer.VERSION_NAME, directory.shards(),
                config.persistentTransportHeartbeatTimeoutMillis);
        this.instances = Objects.requireNonNull(instances, "instances");
        this.playerDimensions = playerDimensions;
        this.blockEntityStore = Objects.requireNonNull(blockEntityStore, "blockEntityStore");
        for (ShardRoute shard : directory.shards()) {
            routesByShardId.put(shard.shardId(), shard);
            stateByShard.put(shard.shardId(), State.UNKNOWN);
            consecutiveHealthFailures.put(shard.shardId(), 0);
            consecutiveHealthSuccesses.put(shard.shardId(), 0);
        }
    }

    public void start() {
        long interval = Math.max(250L, config.shardHealthIntervalMillis);
        scheduler.scheduleWithFixedDelay(this::safeCheckAll, 0L, interval, TimeUnit.MILLISECONDS);
    }

    public void setProtectedChunkPredicate(ProtectedChunkPredicate predicate) {
        protectedChunkPredicate = predicate == null
                ? (shardId, dimension, chunkX, chunkZ) -> false
                : predicate;
    }

    public void addListener(Listener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public boolean isOnline(String shardId) {
        return stateByShard.getOrDefault(shardId, State.UNKNOWN) == State.ONLINE
                && profileCompatible(shardId);
    }

    public boolean isOffline(String shardId) {
        return stateByShard.getOrDefault(shardId, State.UNKNOWN) == State.OFFLINE;
    }

    public boolean isUnavailable(String shardId) {
        State state = stateByShard.getOrDefault(shardId, State.UNKNOWN);
        // A configured world profile is fail-closed, including before the
        // first STATUS heartbeat and during disconnects/identity changes.
        ShardRoute route = routesByShardId.get(shardId);
        if (worldProfileGuard.enforces(route)) {
            return state != State.ONLINE || !profileCompatible(shardId);
        }
        return state == State.OFFLINE || state == State.RECOVERING;
    }

    private boolean profileCompatible(String shardId) {
        if (!worldProfileGuard.enabled()) return true;
        ShardRoute route = routesByShardId.get(shardId);
        return route != null && worldProfileGuard.check(route).compatible();
    }

    /** Human-readable admission status; never suggests a mismatched shard is online. */
    public String stateName(String shardId) {
        ShardRoute route = routesByShardId.get(shardId);
        if (worldProfileGuard.enforces(route)) {
            WorldProfileGuard.Assessment assessment = worldProfileGuard.assess(route);
            if (!assessment.compatible()) {
                return "world-" + assessment.status().name().toLowerCase(java.util.Locale.ROOT);
            }
        }
        return stateByShard.getOrDefault(shardId, State.UNKNOWN).name().toLowerCase(java.util.Locale.ROOT);
    }

    /** Safe for in-game diagnostics: returns status names, not world seeds or paths. */
    public Map<String, String> worldProfileStates() {
        Map<String, String> results = new java.util.LinkedHashMap<>();
        for (ShardRoute shard : directory.shards()) {
            WorldProfileGuard.Assessment assessment = worldProfileGuard.assess(shard);
            results.put(shard.shardId(), assessment.status().name().toLowerCase(java.util.Locale.ROOT));
        }
        return java.util.Collections.unmodifiableMap(results);
    }

    /** Age of the cached health decision, or -1 when no probe has completed yet. */
    public long cachedStatusAgeMillis(String shardId) {
        Long completedAt = lastHealthProbeCompletedMillis.get(shardId);
        return completedAt == null ? -1L : Math.max(0L, System.currentTimeMillis() - completedAt);
    }

    /**
     * Bypasses cached/persistent status and calls the shard HTTP health endpoint directly.
     * Authority release uses this together with successful collision-chunk snapshots.
     */
    public boolean directProbe(ShardRoute shard) {
        return directProbe(shard, config.shardHealthTimeoutMillis);
    }

    /** Direct probe with a caller-specific timeout, used by first-spawn preflight to avoid a long loading screen. */
    public boolean directProbe(ShardRoute shard, long timeoutMillis) {
        if (shard == null || !worldProfileGuard.check(shard).compatible()) {
            return false;
        }
        Duration timeout = Duration.ofMillis(Math.max(50L, timeoutMillis));
        try {
            return shardClient.health(shard, timeout);
        } catch (Throwable t) {
            return false;
        }
    }

    private void safeCheckAll() {
        try {
            checkAll();
        } catch (Throwable t) {
            System.err.println("[gateway] shard health loop failed: " + t.getMessage());
            t.printStackTrace();
        }
    }


    private boolean checkShardHealth(ShardRoute shard, Duration timeout) {
        // Do not allow HTTP health to override a failed world identity check.
        if (!worldProfileGuard.check(shard).compatible()) return false;
        try {
            if (config.persistentTransportEnabled && config.persistentTransportPreferredForHealth && persistentRegistry != null) {
                long heartbeatTimeout = Math.max(500L, config.persistentTransportHeartbeatTimeoutMillis);
                if (persistentRegistry.hasStatus(shard.shardId())) {
                    boolean fresh = persistentRegistry.isFresh(shard.shardId(), heartbeatTimeout);
                    if (!fresh && !config.persistentTransportHealthFallbackToHttp) {
                        return false;
                    }
                    if (fresh) {
                        return true;
                    }
                    // A stale persistent status can happen while rolling from older HTTP-only nodes.
                    // Fall back to HTTP when configured, but keep the persistent debug state visible in logs.
                } else if (!config.persistentTransportHealthFallbackToHttp) {
                    return false;
                }
            }
            return shardClient.health(shard, timeout);
        } finally {
            lastHealthProbeCompletedMillis.put(shard.shardId(), System.currentTimeMillis());
        }
    }

    private void checkAll() {
        Duration timeout = Duration.ofMillis(Math.max(100L, config.shardHealthTimeoutMillis));
        int failureThreshold = Math.max(1, config.shardHealthFailureThreshold);
        int initialOnlineSuccessThreshold = Math.max(1, config.shardInitialOnlineSuccessThreshold);

        for (ShardRoute shard : directory.shards()) {
            String shardId = shard.shardId();
            WorldProfileGuard.Verdict profileVerdict = worldProfileGuard.check(shard);
            if (!profileVerdict.compatible()) {
                String prior = reportedProfileRejects.put(shardId, profileVerdict.reason());
                if (!profileVerdict.reason().equals(prior)) {
                    WorldProfileGuard.Assessment assessment = worldProfileGuard.assess(shard);
                    System.err.printf("[gateway] worldProfile %s shard=%s profile=%s revision=%s reason=%s%n",
                            assessment.status(), shardId, config.worldProfile.profileId, config.worldProfile.revision,
                            assessment.reason());
                }
            } else {
                if (reportedProfileRejects.remove(shardId) != null) {
                    System.out.printf("[gateway] worldProfile ACCEPT shard=%s profile=%s revision=%s%n",
                            shardId, config.worldProfile.profileId, config.worldProfile.revision);
                }
            }
            boolean healthy = profileVerdict.compatible() && checkShardHealth(shard, timeout);
            State previous = stateByShard.getOrDefault(shardId, State.UNKNOWN);

            if (!healthy) {
                consecutiveHealthSuccesses.put(shardId, 0);
                int failures = profileVerdict.compatible()
                        ? consecutiveHealthFailures.merge(shardId, 1, Integer::sum)
                        : failureThreshold;

                // Paper can briefly stall /health while the main thread is generating/loading chunks.
                // A single missed probe must not look like a crashed shard, or every block/chunk action
                // near a Paper-backed region causes OFFLINE -> RECOVERING -> ONLINE flicker.
                if (failures < failureThreshold) {
                    if (previous == State.ONLINE || previous == State.RECOVERING) {
                        System.out.printf("[gateway] shard %s missed health probe %d/%d; keeping state=%s%n",
                                shardId, failures, failureThreshold, previous.name().toLowerCase());
                    }
                    continue;
                }

                if (previous != State.OFFLINE) {
                    stateByShard.put(shardId, State.OFFLINE);
                    onShardOffline(shard, previous);
                }
                continue;
            }

            consecutiveHealthFailures.put(shardId, 0);
            int successes = consecutiveHealthSuccesses.merge(shardId, 1, Integer::sum);

            if (previous == State.UNKNOWN) {
                if (successes >= initialOnlineSuccessThreshold) {
                    stateByShard.put(shardId, State.ONLINE);
                    onShardInitiallyOnline(shard);
                }
            } else if (previous == State.OFFLINE) {
                beginShardRecovery(shard);
            }
            // ONLINE and RECOVERING are intentionally ignored here. RECOVERING is completed by
            // completeShardRecovery after the settle delay, not by the next health poll.
        }
    }

    private void onShardInitiallyOnline(ShardRoute shard) {
        System.out.printf("[gateway] shard %s ONLINE%n", shard.shardId());
        offlineLogThrottle.remove(shard.shardId());
        notifyShardOnline(shard, true);
    }

    private void onShardOffline(ShardRoute shard, State previous) {
        notifyShardUnavailable(shard, "offline");
        int invalidated = shardClient.invalidateShard(shard.shardId());
        System.err.printf("[gateway] shard %s OFFLINE; invalidated %d cached chunks%n", shard.shardId(), invalidated);
        replaceShardOwnedChunksWithEmpty(shard, "offline");
        notifyPlayers(Component.text("ServerMesh shard offline: " + shard.shardId()));
    }

    private void beginShardRecovery(ShardRoute shard) {
        stateByShard.put(shard.shardId(), State.RECOVERING);
        notifyShardUnavailable(shard, "recovering");
        int invalidated = shardClient.invalidateShard(shard.shardId());
        System.out.printf("[gateway] shard %s RECOVERING; invalidated %d cached chunks%n", shard.shardId(), invalidated);
        replaceShardOwnedChunksWithEmpty(shard, "recovering");
        notifyPlayers(Component.text("ServerMesh shard recovering: " + shard.shardId()));

        long delay = Math.max(250L, config.shardRecoverySettleMillis);
        scheduler.schedule(() -> completeShardRecovery(shard), delay, TimeUnit.MILLISECONDS);
    }

    private void completeShardRecovery(ShardRoute shard) {
        if (stateByShard.getOrDefault(shard.shardId(), State.UNKNOWN) != State.RECOVERING) {
            return;
        }

        Duration timeout = Duration.ofMillis(Math.max(100L, config.shardHealthTimeoutMillis));
        if (!checkShardHealth(shard, timeout)) {
            int failureThreshold = Math.max(1, config.shardHealthFailureThreshold);
            int failures = consecutiveHealthFailures.merge(shard.shardId(), 1, Integer::sum);
            consecutiveHealthSuccesses.put(shard.shardId(), 0);
            if (failures < failureThreshold) {
                System.out.printf("[gateway] shard %s missed recovery health probe %d/%d; keeping RECOVERING%n",
                        shard.shardId(), failures, failureThreshold);
                long retryDelay = Math.max(250L, config.shardHealthIntervalMillis);
                scheduler.schedule(() -> completeShardRecovery(shard), retryDelay, TimeUnit.MILLISECONDS);
                return;
            }
            stateByShard.put(shard.shardId(), State.OFFLINE);
            notifyShardUnavailable(shard, "offline");
            System.err.printf("[gateway] shard %s failed recovery health checks; back to OFFLINE%n", shard.shardId());
            notifyPlayers(Component.text("ServerMesh shard offline: " + shard.shardId()));
            return;
        }

        consecutiveHealthFailures.put(shard.shardId(), 0);
        consecutiveHealthSuccesses.merge(shard.shardId(), 1, Integer::sum);
        int invalidated = shardClient.invalidateShard(shard.shardId());
        stateByShard.put(shard.shardId(), State.ONLINE);
        offlineLogThrottle.removeIf(key -> key.equals(shard.shardId()) || key.startsWith(shard.shardId() + ":"));
        System.out.printf("[gateway] shard %s ONLINE after recovery; invalidated %d cached chunks for refresh%n",
                shard.shardId(), invalidated);
        notifyShardOnline(shard, false);
        replaceShardOwnedChunksWithLiveData(shard, "online");
        notifyPlayers(Component.text("ServerMesh shard online: " + shard.shardId()));
    }


    private void notifyShardUnavailable(ShardRoute shard, String stateName) {
        for (Listener listener : listeners) {
            try {
                listener.shardBecameUnavailable(shard, stateName);
            } catch (Throwable t) {
                System.err.printf("[gateway] shard availability listener failed for %s/%s: %s%n",
                        shard.shardId(), stateName, t.getMessage());
            }
        }
    }

    private void notifyShardOnline(ShardRoute shard, boolean initial) {
        for (Listener listener : listeners) {
            try {
                listener.shardBecameOnline(shard, initial);
            } catch (Throwable t) {
                System.err.printf("[gateway] shard online listener failed for %s: %s%n",
                        shard.shardId(), t.getMessage());
            }
        }
    }

    private void notifyPlayers(Component message) {
        for (String dimension : instances.dimensions()) {
            InstanceContainer dimensionInstance = instances.instance(dimension);
            dimensionInstance.scheduleNextTick(inst -> {
                for (Player player : inst.getPlayers()) {
                    player.sendMessage(message);
                }
            });
        }
    }

    private void replaceShardOwnedChunksWithEmpty(ShardRoute shard, String reason) {
        blockEntityStore.removeShard(shard.shardId());
        InstanceContainer dimensionInstance = instances.instance(shard.dimension());
        dimensionInstance.scheduleNextTick(inst -> {
            Set<ChunkPos> affected = currentlyLoadedChunksToBlankForOfflineShard(shard, inst);
            affected.addAll(currentInterestChunksToBlankForOfflineShard(shard, inst));

            int protectedCount = 0;
            for (ChunkPos pos : affected) {
                if (isProtectedChunk(shard, pos)) {
                    protectedCount++;
                    continue;
                }
                Chunk loaded = inst.getChunk(pos.x(), pos.z());
                if (loaded != null) {
                    ChunkSnapshotApplier.rewriteChunkAsEmpty(loaded);
                    forceSendChunkToInterestedPlayers(shard.dimension(), loaded);
                    continue;
                }

                inst.loadChunk(pos.x(), pos.z()).thenAccept(chunk -> inst.scheduleNextTick(tick -> {
                    if (!isUnavailable(shard.shardId()) || isProtectedChunk(shard, pos)) {
                        return;
                    }
                    ChunkSnapshotApplier.rewriteChunkAsEmpty(chunk);
                    forceSendChunkToInterestedPlayers(shard.dimension(), chunk);
                })).exceptionally(error -> {
                    System.err.printf("[gateway] empty replacement for shard %s chunk %d,%d after %s failed: %s%n",
                            shard.shardId(), pos.x(), pos.z(), reason, error.getMessage());
                    return null;
                });
            }

            System.out.printf("[gateway] replaced shard %s (%s) chunks with empty columns after %s: affected=%d protected=%d%n",
                    shard.shardId(), shard.dimension(), reason, affected.size(), protectedCount);
        });
    }

    private boolean isProtectedChunk(ShardRoute shard, ChunkPos pos) {
        try {
            return protectedChunkPredicate.isProtected(
                    shard.shardId(), shard.dimension(), pos.x(), pos.z());
        } catch (Throwable t) {
            System.err.printf("[gateway] protected chunk predicate failed for %s chunk %d,%d: %s%n",
                    shard.shardId(), pos.x(), pos.z(), t.getMessage());
            return false;
        }
    }

    private void replaceShardOwnedChunksWithLiveData(ShardRoute shard, String reason) {
        InstanceContainer dimensionInstance = instances.instance(shard.dimension());
        dimensionInstance.scheduleNextTick(inst -> {
            Set<ChunkPos> refresh = currentInterestChunksOwnedBy(shard, inst);
            refresh.addAll(currentlyLoadedChunksOwnedBy(shard, inst));

            for (ChunkPos pos : refresh) {
                scheduler.execute(() -> replaceOneChunkWithLiveData(shard, pos, reason));
            }

            System.out.printf("[gateway] requested live refresh for shard %s (%s) after %s: refreshRequested=%d%n",
                    shard.shardId(), shard.dimension(), reason, refresh.size());
        });
    }

    private void replaceOneChunkWithLiveData(ShardRoute shard, ChunkPos pos, String reason) {
        if (!isOnline(shard.shardId())) {
            return;
        }
        if (directory.ownerForChunkIfInBounds(shard.dimension(), pos.x(), pos.z())
                .filter(owner -> owner.shardId().equals(shard.shardId()))
                .isEmpty()) {
            // The chunk is in the player's view radius but outside this shard's configured
            // dimension bounds. Do not ask the nearest shard and trigger Paper 404 spam.
            return;
        }

        final ChunkSnapshot snapshot;
        try {
            snapshot = shardClient.chunkSnapshot(shard, pos.x(), pos.z());
        } catch (Exception e) {
            System.err.printf("[gateway] live replacement for shard %s chunk %d,%d after %s failed: %s%n",
                    shard.shardId(), pos.x(), pos.z(), reason, e.getMessage());
            return;
        }

        blockEntityStore.applySnapshot(snapshot);
        InstanceContainer dimensionInstance = instances.instance(shard.dimension());
        dimensionInstance.scheduleNextTick(inst -> {
            if (!isOnline(shard.shardId())) {
                return;
            }

            Chunk loaded = inst.getChunk(pos.x(), pos.z());
            if (loaded != null) {
                ChunkSnapshotApplier.rewriteChunkFromSnapshot(loaded, snapshot);
                forceSendChunkToInterestedPlayers(shard.dimension(), loaded);
                return;
            }

            inst.loadChunk(pos.x(), pos.z()).thenAccept(chunk -> inst.scheduleNextTick(tick -> {
                if (!isOnline(shard.shardId())) {
                    return;
                }
                ChunkSnapshotApplier.rewriteChunkFromSnapshot(chunk, snapshot);
                forceSendChunkToInterestedPlayers(shard.dimension(), chunk);
            })).exceptionally(error -> {
                System.err.printf("[gateway] live load for shard %s chunk %d,%d after %s failed: %s%n",
                        shard.shardId(), pos.x(), pos.z(), reason, error.getMessage());
                return null;
            });
        });
    }

    private Set<ChunkPos> currentlyLoadedChunksOwnedBy(ShardRoute shard, Instance dimensionInstance) {
        Set<ChunkPos> result = new HashSet<>();
        for (Chunk chunk : dimensionInstance.getChunks()) {
            if (chunkBelongsToShard(shard, chunk.getChunkX(), chunk.getChunkZ(), false)) {
                result.add(new ChunkPos(chunk.getChunkX(), chunk.getChunkZ()));
            }
        }
        return result;
    }

    private Set<ChunkPos> currentlyLoadedChunksToBlankForOfflineShard(ShardRoute shard, Instance dimensionInstance) {
        Set<ChunkPos> result = new HashSet<>();
        for (Chunk chunk : dimensionInstance.getChunks()) {
            if (chunkBelongsToShard(shard, chunk.getChunkX(), chunk.getChunkZ(), true)) {
                result.add(new ChunkPos(chunk.getChunkX(), chunk.getChunkZ()));
            }
        }
        return result;
    }

    private Set<ChunkPos> currentInterestChunksOwnedBy(ShardRoute shard, Instance dimensionInstance) {
        return currentInterestChunksForShard(shard, dimensionInstance, false);
    }

    private Set<ChunkPos> currentInterestChunksToBlankForOfflineShard(ShardRoute shard, Instance dimensionInstance) {
        return currentInterestChunksForShard(shard, dimensionInstance, true);
    }

    private Set<ChunkPos> currentInterestChunksForShard(ShardRoute shard, Instance dimensionInstance, boolean includeFallbackUnownedChunks) {
        Set<ChunkPos> result = new HashSet<>();
        int radius = Math.max(1, config.streamRadiusChunks) + 1;
        String shardDimension = MeshDimension.normalize(shard.dimension());
        for (Player player : dimensionInstance.getPlayers()) {
            if (!playerInDimension(player, shardDimension)) {
                continue;
            }
            int centerChunkX = Math.floorDiv((int) Math.floor(player.getPosition().x()), 16);
            int centerChunkZ = Math.floorDiv((int) Math.floor(player.getPosition().z()), 16);
            for (int cx = centerChunkX - radius; cx <= centerChunkX + radius; cx++) {
                for (int cz = centerChunkZ - radius; cz <= centerChunkZ + radius; cz++) {
                    if (chunkBelongsToShard(shard, cx, cz, includeFallbackUnownedChunks)) {
                        result.add(new ChunkPos(cx, cz));
                    }
                }
            }
        }
        return result;
    }

    private boolean chunkBelongsToShard(ShardRoute shard, int chunkX, int chunkZ, boolean includeFallbackUnownedChunks) {
        String shardDimension = MeshDimension.normalize(shard.dimension());
        Optional<ShardRoute> strictOwner = directory.ownerForChunkIfInBounds(shardDimension, chunkX, chunkZ);
        if (strictOwner.isPresent()) {
            return strictOwner.get().shardId().equals(shard.shardId());
        }
        if (!includeFallbackUnownedChunks) {
            return false;
        }

        // Offline cleanup must also clear stale client columns that were previously loaded
        // through a fallback/nearest-shard path before strict dimension+bounds ownership was
        // introduced. This is safe for offline blanking because no Paper snapshot is requested.
        ShardRoute fallbackOwner = directory.ownerForChunk(shardDimension, chunkX, chunkZ);
        return fallbackOwner.shardId().equals(shard.shardId());
    }

    private void forceSendChunkToInterestedPlayers(String dimension, Chunk chunk) {
        String normalizedDimension = MeshDimension.normalize(dimension);
        ChunkPos pos = new ChunkPos(chunk.getChunkX(), chunk.getChunkZ());
        List<Player> targets = new ArrayList<>();
        InstanceContainer dimensionInstance = instances.instance(normalizedDimension);
        for (Player player : dimensionInstance.getPlayers()) {
            if (isInPlayerRefreshWindow(player, normalizedDimension, pos)) {
                targets.add(player);
            }
        }
        if (targets.isEmpty()) {
            return;
        }

        for (Player player : targets) {
            player.sendPacket(new ChunkBatchStartPacket());
            player.sendPacket(chunk.getFullDataPacket());
            player.sendPacket(new ChunkBatchFinishedPacket(1));
        }
    }

    private boolean isInPlayerRefreshWindow(Player player, String dimension, ChunkPos pos) {
        if (!playerInDimension(player, dimension)) {
            return false;
        }
        int radius = Math.max(1, config.streamRadiusChunks) + 2;
        int centerChunkX = Math.floorDiv((int) Math.floor(player.getPosition().x()), 16);
        int centerChunkZ = Math.floorDiv((int) Math.floor(player.getPosition().z()), 16);
        return Math.abs(pos.x() - centerChunkX) <= radius && Math.abs(pos.z() - centerChunkZ) <= radius;
    }

    private boolean playerInDimension(Player player, String dimension) {
        if (playerDimensions == null) {
            return true;
        }
        return MeshDimension.normalize(dimension).equals(playerDimensions.dimension(player));
    }

    public void applyAuthoritativeSnapshot(ChunkSnapshot snapshot, String reason) {
        blockEntityStore.applySnapshot(snapshot);
        String dimension = MeshDimension.normalize(snapshot.dimension());
        InstanceContainer dimensionInstance = instances.instance(dimension);
        dimensionInstance.scheduleNextTick(inst -> {
            Chunk loaded = inst.getChunk(snapshot.chunkX(), snapshot.chunkZ());
            if (loaded != null) {
                ChunkSnapshotApplier.rewriteChunkFromSnapshot(loaded, snapshot);
                forceSendChunkToInterestedPlayers(dimension, loaded);
                return;
            }

            inst.loadChunk(snapshot.chunkX(), snapshot.chunkZ()).thenAccept(chunk -> inst.scheduleNextTick(tick -> {
                ChunkSnapshotApplier.rewriteChunkFromSnapshot(chunk, snapshot);
                forceSendChunkToInterestedPlayers(dimension, chunk);
            })).exceptionally(error -> {
                System.err.printf("[gateway] authoritative chunk refresh %s %d,%d after %s failed: %s%n",
                        dimension, snapshot.chunkX(), snapshot.chunkZ(), reason, error.getMessage());
                return null;
            });
        });
    }

    /**
     * Failed initial chunk generation must never become permanent diagnostic
     * terrain. Minestom caches a generated chunk even if Generator#generate
     * throws, so schedule an authoritative overwrite once the snapshot can
     * be obtained. At most one pending repair per chunk; retry work does
     * not run on the health monitor's own scheduler or the Minestom tick.
     */
    public void scheduleTransientChunkRepair(ShardRoute shard, int chunkX, int chunkZ, String failure) {
        String key = shard.shardId() + ":" + chunkX + ":" + chunkZ;
        if (pendingChunkRepairs.contains(key)) return;
        if (pendingChunkRepairs.size() >= MAX_PENDING_CHUNK_REPAIRS) {
            System.err.printf("[gateway] chunk repair queue full shard=%s chunk=%d,%d"
                            + " (no fake terrain was written; repair must be retried on shard recovery)%n",
                    shard.shardId(), chunkX, chunkZ);
            return;
        }
        if (!pendingChunkRepairs.add(key)) return;
        System.err.printf("[gateway] deferred authoritative chunk repair shard=%s chunk=%d,%d cause=%s%n",
                shard.shardId(), chunkX, chunkZ, failure);
        scheduleChunkRepair(shard, chunkX, chunkZ, key, 1, 400L);
    }

    private void scheduleChunkRepair(ShardRoute shard, int chunkX, int chunkZ,
                                     String key, int attempt, long delayMillis) {
        try {
            chunkRepairScheduler.schedule(() -> {
                if (!isOnline(shard.shardId())
                        || directory.ownerForChunkIfInBounds(shard.dimension(), chunkX, chunkZ)
                                .filter(owner -> owner.shardId().equals(shard.shardId())).isEmpty()) {
                    // Shard recovery already rewrites all interested/loaded
                    // chunks; never apply snapshots from an unavailable owner.
                    pendingChunkRepairs.remove(key);
                    return;
                }
                try {
                    ChunkSnapshot snapshot = shardClient.chunkSnapshot(shard, chunkX, chunkZ);
                    if (!isOnline(shard.shardId())) {
                        pendingChunkRepairs.remove(key);
                        return;
                    }
                    // Commit only on the Minestom instance tick and only
                    // while this shard remains authoritative/online.
                    applyTransientRepairSnapshot(shard, snapshot).whenComplete((committed, error) -> {
                        if (error != null) {
                            if (attempt == 1 || attempt % 10 == 0) {
                                System.err.printf("[gateway] chunk repair apply retry shard=%s chunk=%d,%d"
                                                + " attempt=%d cause=%s%n",
                                        shard.shardId(), chunkX, chunkZ, attempt, error.getMessage());
                            }
                            scheduleChunkRepair(shard, chunkX, chunkZ, key, attempt + 1,
                                    Math.min(5000L, delayMillis * 2L));
                        } else {
                            pendingChunkRepairs.remove(key);
                            if (Boolean.TRUE.equals(committed)) {
                                System.out.printf("[gateway] repaired transient chunk shard=%s chunk=%d,%d"
                                                + " attempts=%d%n", shard.shardId(), chunkX, chunkZ, attempt);
                            }
                        }
                    });
                } catch (Exception failure) {
                    if (attempt == 1 || attempt % 10 == 0) {
                        System.err.printf("[gateway] deferred chunk repair retry shard=%s chunk=%d,%d attempt=%d"
                                        + " cause=%s%n",
                                shard.shardId(), chunkX, chunkZ, attempt, failure.getMessage());
                    }
                    scheduleChunkRepair(shard, chunkX, chunkZ, key, attempt + 1,
                            Math.min(5000L, delayMillis * 2L));
                }
            }, delayMillis, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException closed) {
            pendingChunkRepairs.remove(key);
        }
    }

    private java.util.concurrent.CompletableFuture<Boolean> applyTransientRepairSnapshot(
            ShardRoute shard, ChunkSnapshot snapshot) {
        java.util.concurrent.CompletableFuture<Boolean> result = new java.util.concurrent.CompletableFuture<>();
        InstanceContainer instance = instances.instance(shard.dimension());
        instance.scheduleNextTick(inst -> {
            if (!isOnline(shard.shardId())) {
                result.complete(false);
                return;
            }
            Chunk current = inst.getChunk(snapshot.chunkX(), snapshot.chunkZ());
            if (current != null) {
                try {
                    applyRepairToLoadedChunk(shard, snapshot, current);
                    result.complete(true);
                } catch (Throwable error) {
                    result.completeExceptionally(error);
                }
                return;
            }
            // The first generator may still be finishing. Wait for the same
            // chunk to enter the Minestom cache, then update on a tick.
            inst.loadChunk(snapshot.chunkX(), snapshot.chunkZ())
                    .whenComplete((chunk, error) -> {
                        if (error != null) {
                            result.completeExceptionally(error);
                            return;
                        }
                        inst.scheduleNextTick(tick -> {
                            if (!isOnline(shard.shardId())) {
                                result.complete(false);
                                return;
                            }
                            try {
                                applyRepairToLoadedChunk(shard, snapshot, chunk);
                                result.complete(true);
                            } catch (Throwable applyError) {
                                result.completeExceptionally(applyError);
                            }
                        });
                    });
        });
        return result;
    }

    private void applyRepairToLoadedChunk(ShardRoute shard, ChunkSnapshot snapshot, Chunk chunk) {
        if (!isOnline(shard.shardId())) return;
        blockEntityStore.applySnapshot(snapshot);
        ChunkSnapshotApplier.rewriteChunkFromSnapshot(chunk, snapshot);
        forceSendChunkToInterestedPlayers(shard.dimension(), chunk);
    }

    public void logUnavailableChunkOnce(String shardId, int chunkX, int chunkZ) {
        String key = shardId + ":" + chunkX + ":" + chunkZ;
        if (offlineLogThrottle.add(key)) {
            System.err.printf("[gateway] chunk %d,%d owned by unavailable shard %s (%s); sending empty fallback%n",
    chunkX, chunkZ, shardId, stateName(shardId));
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        chunkRepairScheduler.shutdownNow();
        pendingChunkRepairs.clear();
    }
}