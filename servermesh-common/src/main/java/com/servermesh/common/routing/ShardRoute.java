package com.servermesh.common.routing;

import com.servermesh.common.world.MeshDimension;

/** Gateway-side definition of a shard/control endpoint and its static region. */
public record ShardRoute(
        String shardId,
        String endpoint,
        RegionBounds bounds,
        String dimension
) {
    public ShardRoute(String shardId, String endpoint, RegionBounds bounds) {
        this(shardId, endpoint, bounds, MeshDimension.OVERWORLD);
    }

    public ShardRoute {
        if (shardId == null || shardId.isBlank()) {
            throw new IllegalArgumentException("shardId is required");
        }
        if (endpoint == null) {
            endpoint = "";
        }
        if (bounds == null) {
            throw new IllegalArgumentException("bounds is required for shard " + shardId);
        }
        dimension = MeshDimension.normalize(dimension);
    }
}
