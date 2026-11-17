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

import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.instance.generator.Generator;

import org.jetbrains.annotations.NotNull;

public final class MeshChunkGenerator implements Generator {
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final BlockEntityStore blockEntityStore;
    private final String dimension;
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

        try {
            ChunkSnapshot snapshot = shardClient.chunkSnapshot(owner, chunkX, chunkZ);
            blockEntityStore.applySnapshot(snapshot);
            ChunkSnapshotApplier.applyToGeneration(unit, snapshot);
        } catch (Exception e) {
            String message = String.valueOf(e.getMessage());
            if (isOutsideShardBounds(message)) {
                if (shouldLogFailure("outside-bounds:" + dimension + ":" + owner.shardId(), 5000L)) {
                    System.err.printf("[gateway] chunk stream rejected by %s for %s at %d,%d: %s. Check Paper adapter bounds/dimension against gateway route; suppressing repeats for 5s.%n",
                            owner.shardId(), dimension, chunkX, chunkZ, message);
                }
                return;
            }
            System.err.printf("[gateway] failed to stream chunk %d,%d from %s: %s%n",
                    chunkX, chunkZ, owner.shardId(), message);
            unit.modifier().fillHeight(0, 78, Block.STONE);
            unit.modifier().fillHeight(78, 80, Block.DIRT);
            unit.modifier().fillHeight(80, 81, Block.RED_CONCRETE);
        }
    }

    private boolean shouldLogFailure(String key, long intervalMillis) {
        long now = System.currentTimeMillis();
        Long previous = throttledFailureLogs.get(key);
        if (previous != null && now - previous < intervalMillis) {
            return false;
        }
        throttledFailureLogs.put(key, now);
        return true;
    }

    private static boolean isOutsideShardBounds(String message) {
        return message != null && message.contains("chunk is outside shard bounds");
    }

}