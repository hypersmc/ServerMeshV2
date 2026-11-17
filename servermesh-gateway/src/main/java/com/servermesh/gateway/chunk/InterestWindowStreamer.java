package com.servermesh.gateway.chunk;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.InstanceContainer;
import com.servermesh.gateway.world.GatewayDimensionInstances;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class InterestWindowStreamer implements AutoCloseable {
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final GatewayDimensionInstances instances;
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Set<String> requestedWindows = ConcurrentHashMap.newKeySet();

    public InterestWindowStreamer(GatewayConfig config, RegionDirectory directory, MeshNodeClient shardClient, ShardHealthMonitor healthMonitor, InstanceContainer instance) {
        this(config, directory, shardClient, healthMonitor, GatewayDimensionInstances.single(instance, config));
    }

    public InterestWindowStreamer(GatewayConfig config, RegionDirectory directory, MeshNodeClient shardClient, ShardHealthMonitor healthMonitor, GatewayDimensionInstances instances) {
        this.config = config;
        this.directory = directory;
        this.shardClient = shardClient;
        this.healthMonitor = healthMonitor;
        this.instances = instances;
    }

    public void update(UUID playerId, Pos position) {
        update(playerId, MeshDimension.OVERWORLD, position);
    }

    public void update(UUID playerId, String dimension, Pos position) {
        String normalizedDimension = MeshDimension.normalize(dimension);
        int centerChunkX = Math.floorDiv((int) Math.floor(position.x()), 16);
        int centerChunkZ = Math.floorDiv((int) Math.floor(position.z()), 16);
        String windowKey = playerId + ":" + normalizedDimension + ":" + centerChunkX + ":" + centerChunkZ;
        if (!requestedWindows.add(windowKey)) return;

        executor.submit(() -> {
            prewarmShards(normalizedDimension, position);
            loadGatewayChunks(normalizedDimension, centerChunkX, centerChunkZ);
        });
    }

    public void clear(UUID playerId) {
        if (playerId == null) {
            return;
        }
        String prefix = playerId + ":";
        requestedWindows.removeIf(key -> key.startsWith(prefix));
    }

    public void clear(UUID playerId, String dimension) {
        if (playerId == null) {
            return;
        }
        String normalizedDimension = MeshDimension.normalize(dimension);
        String prefix = playerId + ":" + normalizedDimension + ":";
        requestedWindows.removeIf(key -> key.startsWith(prefix));
    }

    private void prewarmShards(String dimension, Pos position) {
        PrewarmChunksRequest request = new PrewarmChunksRequest(dimension, position.x(), position.z(), config.prewarmRadiusChunks);
        for (ShardRoute shard : directory.shards(dimension)) {
            if (!healthMonitor.isOnline(shard.shardId())) {
                continue;
            }
            shardClient.prewarm(shard, request);
        }
    }

    private void loadGatewayChunks(String dimension, int centerChunkX, int centerChunkZ) {
        InstanceContainer instance = instances.instance(dimension);
        int radius = Math.max(1, config.streamRadiusChunks);

        // Minestom chunk/lighting state is not a good place for arbitrary worker-thread
        // mutation. Keep shard prewarm/network work on the executor, but request gateway
        // chunk loads on the instance tick thread so LightingChunk palette/light state is
        // built in the same ordering as normal instance activity. This is a narrow
        // mitigation for palette crashes during handoff without disabling lighting.
        instance.scheduleNextTick(inst -> {
            for (int cx = centerChunkX - radius; cx <= centerChunkX + radius; cx++) {
                for (int cz = centerChunkZ - radius; cz <= centerChunkZ + radius; cz++) {
                    int loadChunkX = cx;
                    int loadChunkZ = cz;
                    inst.loadChunk(loadChunkX, loadChunkZ).exceptionally(error -> {
                        System.err.printf("[gateway] loadChunk %s %d,%d failed: %s%n",
                                dimension, loadChunkX, loadChunkZ, error.getMessage());
                        return null;
                    });
                }
            }
        });
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}