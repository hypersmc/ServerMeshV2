package com.servermesh.gateway.routing;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.MeshDimension;

import java.util.List;
import java.util.Optional;

public final class RegionDirectory {
    private final List<ShardRoute> shards;

    public RegionDirectory(List<ShardRoute> shards) {
        if (shards == null || shards.isEmpty()) {
            throw new IllegalArgumentException("At least one shard route is required");
        }
        this.shards = List.copyOf(shards);
        warnOverlappingRoutes();
    }

    public List<ShardRoute> shards() {
        return shards;
    }

    public List<ShardRoute> shards(String dimension) {
        String normalized = MeshDimension.normalize(dimension);
        return shards.stream()
                .filter(route -> normalized.equals(route.dimension()))
                .toList();
    }

    public ShardRoute ownerForBlock(double x, double z) {
        return ownerForBlock(MeshDimension.OVERWORLD, x, z);
    }

    public ShardRoute ownerForBlock(String dimension, double x, double z) {
        String normalized = MeshDimension.normalize(dimension);
        List<ShardRoute> candidates = requireDimensionRoutes(normalized);
        return candidates.stream()
                .filter(route -> route.bounds().containsBlock(x, z))
                .min((a, b) -> Long.compare(regionArea(a), regionArea(b)))
                .orElseGet(() -> nearestByX(candidates, x));
    }


    public Optional<ShardRoute> ownerForBlockIfInBounds(String dimension, double x, double z) {
        String normalized = MeshDimension.normalize(dimension);
        return shards(normalized).stream()
                .filter(route -> route.bounds().containsBlock(x, z))
                .findFirst();
    }

    public ShardRoute ownerForChunk(int chunkX, int chunkZ) {
        return ownerForChunk(MeshDimension.OVERWORLD, chunkX, chunkZ);
    }

    public ShardRoute ownerForChunk(String dimension, int chunkX, int chunkZ) {
        String normalized = MeshDimension.normalize(dimension);
        List<ShardRoute> candidates = requireDimensionRoutes(normalized);
        return candidates.stream()
                .filter(route -> route.bounds().containsChunkCenter(chunkX, chunkZ))
                .min((a, b) -> Long.compare(regionArea(a), regionArea(b)))
                .orElseGet(() -> nearestByX(candidates, chunkX * 16 + 8));
    }


    public Optional<ShardRoute> ownerForChunkIfInBounds(String dimension, int chunkX, int chunkZ) {
        String normalized = MeshDimension.normalize(dimension);
        return shards(normalized).stream()
                .filter(route -> route.bounds().containsChunkCenter(chunkX, chunkZ))
                .findFirst();
    }

    public Optional<ShardRoute> byId(String shardId) {
        return shards.stream().filter(route -> route.shardId().equals(shardId)).findFirst();
    }

    public Optional<ShardRoute> byId(String dimension, String shardId) {
        String normalized = MeshDimension.normalize(dimension);
        return shards.stream()
                .filter(route -> route.shardId().equals(shardId))
                .filter(route -> normalized.equals(route.dimension()))
                .findFirst();
    }


    public boolean hasDimension(String dimension) {
        return !shards(dimension).isEmpty();
    }

    private List<ShardRoute> requireDimensionRoutes(String normalizedDimension) {
        List<ShardRoute> candidates = shards(normalizedDimension);
        if (candidates.isEmpty()) {
            throw new IllegalStateException("No shard routes configured for mesh dimension " + normalizedDimension);
        }
        return candidates;
    }

    private void warnOverlappingRoutes() {
        for (int i = 0; i < shards.size(); i++) {
            ShardRoute a = shards.get(i);
            for (int j = i + 1; j < shards.size(); j++) {
                ShardRoute b = shards.get(j);
                if (!a.dimension().equals(b.dimension())) {
                    continue;
                }
                if (overlaps(a, b)) {
                    System.err.printf("[gateway] warning: shard routes overlap in %s: %s and %s; most-specific bounds will win for ownership%n",
                            a.dimension(), a.shardId(), b.shardId());
                }
            }
        }
    }

    private static boolean overlaps(ShardRoute a, ShardRoute b) {
        return a.bounds().minX() <= b.bounds().maxX()
                && a.bounds().maxX() >= b.bounds().minX()
                && a.bounds().minZ() <= b.bounds().maxZ()
                && a.bounds().maxZ() >= b.bounds().minZ();
    }

    private static long regionArea(ShardRoute route) {
        long width = Math.max(1L, (long) route.bounds().maxX() - (long) route.bounds().minX() + 1L);
        long depth = Math.max(1L, (long) route.bounds().maxZ() - (long) route.bounds().minZ() + 1L);
        if (width > Long.MAX_VALUE / depth) {
            return Long.MAX_VALUE;
        }
        return width * depth;
    }

    private ShardRoute nearestByX(List<ShardRoute> candidates, double x) {
        List<ShardRoute> source = candidates == null || candidates.isEmpty() ? shards : candidates;
        ShardRoute best = source.getFirst();
        double bestDistance = Double.MAX_VALUE;
        for (ShardRoute shard : source) {
            double min = shard.bounds().minX();
            double max = shard.bounds().maxX();
            double distance = x < min ? min - x : x > max ? x - max : 0;
            if (distance < bestDistance) {
                best = shard;
                bestDistance = distance;
            }
        }
        return best;
    }
}
