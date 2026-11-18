package com.servermesh.gateway.chunk;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.LightingChunk;
import com.servermesh.gateway.world.GatewayDimensionInstances;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class InterestWindowStreamer implements AutoCloseable {
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final GatewayDimensionInstances instances;
    private final ChunkStreamDiagnostics diagnostics;
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    // Relight after Paper-backed chunks finish arriving, not during generation or
    // on the Minestom tick thread. A single worker avoids overlapping expensive
    // world-light passes from adjacent player interest windows.
    private final ExecutorService lightingExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "servermesh-stream-lighting");
        thread.setDaemon(true);
        return thread;
    });
    private final Set<String> requestedWindows = ConcurrentHashMap.newKeySet();

    public InterestWindowStreamer(GatewayConfig config, RegionDirectory directory, MeshNodeClient shardClient, ShardHealthMonitor healthMonitor, InstanceContainer instance) {
        this(config, directory, shardClient, healthMonitor, GatewayDimensionInstances.single(instance, config));
    }

    public InterestWindowStreamer(GatewayConfig config, RegionDirectory directory, MeshNodeClient shardClient, ShardHealthMonitor healthMonitor, GatewayDimensionInstances instances) {
        this(config, directory, shardClient, healthMonitor, instances, null);
    }

    public InterestWindowStreamer(GatewayConfig config, RegionDirectory directory, MeshNodeClient shardClient, ShardHealthMonitor healthMonitor,
                                  GatewayDimensionInstances instances, ChunkStreamDiagnostics diagnostics) {
        this.diagnostics = diagnostics;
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
        update(playerId, dimension, position, "unspecified");
    }

    public void update(UUID playerId, String dimension, Pos position, String reason) {
        String normalizedDimension = MeshDimension.normalize(dimension);
        int centerChunkX = Math.floorDiv((int) Math.floor(position.x()), 16);
        int centerChunkZ = Math.floorDiv((int) Math.floor(position.z()), 16);
        String windowKey = playerId + ":" + normalizedDimension + ":" + centerChunkX + ":" + centerChunkZ;
        if (!requestedWindows.add(windowKey)) return;
        if (diagnostics != null) diagnostics.window(playerId, normalizedDimension, position, reason);

        executor.submit(() -> {
            prewarmShards(playerId, normalizedDimension, position);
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

    private void prewarmShards(UUID playerId, String dimension, Pos position) {
        PrewarmChunksRequest request = new PrewarmChunksRequest(dimension, position.x(), position.z(), config.prewarmRadiusChunks);
        for (ShardRoute shard : directory.shards(dimension)) {
            if (!healthMonitor.isOnline(shard.shardId())) {
                continue;
            }
            if (diagnostics != null) diagnostics.prewarm(playerId, dimension, shard.shardId(), position);
            shardClient.prewarm(shard, request);
        }
    }

    private void loadGatewayChunks(String dimension, int centerChunkX, int centerChunkZ) {
        InstanceContainer instance = instances.instance(dimension);
        int radius = Math.max(1, config.streamRadiusChunks);

        // Minestom chunk/lighting state is not a good place for arbitrary worker-thread
        // mutation. Keep shard prewarm/network work on the executor, but request gateway
        // chunk loads on the instance tick thread so LightingChunk palette/light state is
        // built in the same ordering as normal instance activity.
        instance.scheduleNextTick(inst -> {
            List<CompletableFuture<Chunk>> newChunkLoads = new ArrayList<>();
            for (int cx = centerChunkX - radius; cx <= centerChunkX + radius; cx++) {
                for (int cz = centerChunkZ - radius; cz <= centerChunkZ + radius; cz++) {
                    int loadChunkX = cx;
                    int loadChunkZ = cz;
                    Chunk current = inst.getChunk(cx, cz);
                    if (current != null && current.isLoaded()) {
                        continue;
                    }
                    CompletableFuture<Chunk> load = inst.loadChunk(loadChunkX, loadChunkZ)
                            .whenComplete((chunk, error) -> {
                                if (error != null) {
                                    System.err.printf("[gateway] loadChunk %s %d,%d failed: %s%n",
                                            dimension, loadChunkX, loadChunkZ, error.getMessage());
                                }
                            });
                    newChunkLoads.add(load);
                }
            }
            if (newChunkLoads.isEmpty()) {
                return;
            }

            // LightingChunk calculates skylight with neighboring terrain. Initial chunk
            // packets can reach a player before those neighbors have finished loading,
            // leaving visible dark patches. Relight once this window's new loads settle,
            // then send light-only updates to viewers. Existing loaded chunks are not
            // pointlessly relit each time a player enters another chunk.
            CompletableFuture.allOf(newChunkLoads.toArray(CompletableFuture[]::new))
                    .whenComplete((ignored, error) ->
                            CompletableFuture.runAsync(() -> relightNewChunks(instance, dimension, newChunkLoads), lightingExecutor)
                                    .exceptionally(relightError -> {
                                        System.err.printf("[gateway] deferred relight %s failed: %s%n",
                                                dimension, relightError.getMessage());
                                        return null;
                                    }));
        });
    }

    private void relightNewChunks(InstanceContainer instance, String dimension,
                                  List<CompletableFuture<Chunk>> loads) {
        List<Chunk> loadedChunks = new ArrayList<>(loads.size());
        for (CompletableFuture<Chunk> load : loads) {
            if (load.isCompletedExceptionally() || load.isCancelled()) {
                continue;
            }
            Chunk chunk = load.getNow(null);
            if (chunk instanceof LightingChunk && chunk.isLoaded()) {
                loadedChunks.add(chunk);
            }
        }
        if (loadedChunks.isEmpty()) {
            return;
        }

        // Minestom's relight() is thread-safe and updates the affected neighbors.
        List<Chunk> affected = LightingChunk.relight(instance, loadedChunks);
        instance.scheduleNextTick(inst -> {
            for (Chunk chunk : affected) {
                if (chunk instanceof LightingChunk lightingChunk && chunk.isLoaded()
                        && inst.getChunk(chunk.getChunkX(), chunk.getChunkZ()) == chunk) {
                    lightingChunk.sendLighting();
                }
            }
        });
        System.out.printf("[gateway] relit %d newly streamed %s chunks; affected=%d%n",
                loadedChunks.size(), dimension, affected.size());
    }

    @Override
    public void close() {
        executor.shutdownNow();
        lightingExecutor.shutdownNow();
    }
}