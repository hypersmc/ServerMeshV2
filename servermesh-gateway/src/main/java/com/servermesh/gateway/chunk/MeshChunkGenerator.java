package com.servermesh.gateway.chunk;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.MeshDimension;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import com.servermesh.gateway.block.BlockEntityStore;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.instance.generator.Generator;

import org.jetbrains.annotations.NotNull;

public final class MeshChunkGenerator implements Generator {
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final BlockEntityStore blockEntityStore;
    private final String dimension;
    private final ChunkStreamDiagnostics diagnostics;
    private final Map<String, Long> throttledFailureLogs = new ConcurrentHashMap<>();

    public MeshChunkGenerator(RegionDirectory directory,
                       MeshNodeClient shardClient,
                       ShardHealthMonitor healthMonitor,
                       BlockEntityStore blockEntityStore) {
        this(directory, shardClient, healthMonitor, blockEntityStore, MeshDimension.OVERWORLD);
    }

    public MeshChunkGenerator(RegionDirectory directory,
                       MeshNodeClient shardClient,
                       ShardHealthMonitor healthMonitor,
                       BlockEntityStore blockEntityStore,
                       String dimension) {
        this(directory, shardClient, healthMonitor, blockEntityStore, dimension, null);
    }

    public MeshChunkGenerator(RegionDirectory directory,
                       MeshNodeClient shardClient,
                       ShardHealthMonitor healthMonitor,
                       BlockEntityStore blockEntityStore,
                       String dimension,
                       ChunkStreamDiagnostics diagnostics) {
        this.diagnostics = diagnostics;
        this.directory = directory;
        this.shardClient = shardClient;
        this.healthMonitor = healthMonitor;
        this.blockEntityStore = blockEntityStore;
        this.dimension = MeshDimension.normalize(dimension);
    }

    @Override
    public void generate(@NotNull GenerationUnit unit) {
        int chunkX = unit.absoluteStart().chunkX();
        int chunkZ = unit.absoluteStart().chunkZ();
        Optional<ShardRoute> strictOwner = directory.ownerForChunkIfInBounds(dimension, chunkX, chunkZ);
        if (strictOwner.isEmpty()) {
            // No configured shard owns this dimension chunk. Leave it empty instead of asking
            // the nearest shard and getting noisy/incorrect 404s from Paper.
            return;
        }
        ShardRoute owner = strictOwner.get();

        if (healthMonitor.isUnavailable(owner.shardId())) {
            // Empty fallback: the owning shard is gone or still recovering, so the gateway intentionally
            // stops presenting that region as valid terrain until recovery has completed and the monitor
            // forces a chunk reload from the real shard data.
            healthMonitor.logUnavailableChunkOnce(owner.shardId(), chunkX, chunkZ);
            return;
        }

        if (diagnostics != null) diagnostics.requested(dimension, owner.shardId(), chunkX, chunkZ);
        try {
            boolean timing = diagnostics != null && diagnostics.enabled();
            long startedAt = timing ? System.nanoTime() : 0L;
            ChunkFetchRetry.Result<ChunkSnapshot> result = ChunkFetchRetry.fetch(
                    () -> shardClient.chunkSnapshot(owner, chunkX, chunkZ),
                    () -> healthMonitor.isOnline(owner.shardId()));
            ChunkSnapshot snapshot = result.value();
            if (result.attempts() > 1) {
                System.out.printf("[gateway] chunk fetch recovered after retry shard=%s"
                                + " dimension=%s chunk=%d,%d attempts=%d%n",
                        owner.shardId(), dimension, chunkX, chunkZ, result.attempts());
            }
            long fetchedAt = timing ? System.nanoTime() : 0L;
            blockEntityStore.applySnapshot(snapshot);
            long entitiesAt = timing ? System.nanoTime() : 0L;
            ChunkSnapshotApplier.applyToGeneration(unit, snapshot);
            if (timing) {
                long doneAt = System.nanoTime();
                diagnostics.generationTiming(owner.shardId(), fetchedAt - startedAt,
                        entitiesAt - fetchedAt, doneAt - entitiesAt, doneAt - startedAt);
            }
            if (diagnostics != null) diagnostics.completed(owner.shardId());
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            String message = String.valueOf(e.getMessage());
            if (diagnostics != null) diagnostics.failed(owner.shardId(), message);
            if (isOutsideShardBounds(message)) {
                if (shouldLogFailure("outside-bounds:" + dimension + ":" + owner.shardId(), 5000L)) {
                    System.err.printf("[gateway] chunk stream rejected by %s for %s at %d,%d: %s. Check Paper adapter bounds/dimension against gateway route; suppressing repeats for 5s.%n",
                            owner.shardId(), dimension, chunkX, chunkZ, message);
                }
                return;
            }
            if (message.contains("native chunk pending request limit reached")) {
                // This is a per-shard queue saturation condition, not hundreds
                // of unrelated exceptions. Report a representative sample
                // every five seconds and preserve current fallback behavior.
                if (shouldLogFailure("native-capacity:" + dimension + ":" + owner.shardId(), 5000L)) {
                    System.err.printf("[gateway] native chunk capacity saturated shard=%s dimension=%s sample=%d,%d"
                                    + " (other failures suppressed for 5s; see chunkdiag summary if enabled)%n",
                            owner.shardId(), dimension, chunkX, chunkZ);
                }
            } else {
                System.err.printf("[gateway] failed to stream chunk %d,%d from %s: %s%n",
                        chunkX, chunkZ, owner.shardId(), message);
            }
            // Minestom swallows generator exceptions and caches the result.
            // Never replace unavailable authoritative data with fabricated
            // stone/dirt/red-concrete terrain. Leave the chunk empty while
            // a bounded, deduplicated retry repairs it from Paper, including
            // a full chunk resend to nearby players.
            healthMonitor.scheduleTransientChunkRepair(owner, chunkX, chunkZ, message);
        }
    }

    private boolean shouldLogFailure(String key, long intervalMillis) {
        long now = System.currentTimeMillis();
        java.util.concurrent.atomic.AtomicBoolean allowed = new java.util.concurrent.atomic.AtomicBoolean();
        throttledFailureLogs.compute(key, (ignored, last) -> {
            if (last == null || now - last >= intervalMillis) {
                allowed.set(true);
                return now;
            }
            return last;
        });
        return allowed.get();
    }

    private static boolean isOutsideShardBounds(String message) {
        return message != null && message.contains("chunk is outside shard bounds");
    }

}