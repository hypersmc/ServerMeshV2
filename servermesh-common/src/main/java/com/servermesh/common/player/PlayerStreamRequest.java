package com.servermesh.common.player;

import com.servermesh.common.world.MeshDimension;

/** Request nearby semantic player snapshots from a shard. */
public record PlayerStreamRequest(
        String dimension,
        double centerX,
        double centerY,
        double centerZ,
        double radiusBlocks,
        boolean includeShadows
) {
    public PlayerStreamRequest(double centerX, double centerY, double centerZ, double radiusBlocks, boolean includeShadows) {
        this(MeshDimension.OVERWORLD, centerX, centerY, centerZ, radiusBlocks, includeShadows);
    }

    public PlayerStreamRequest {
        dimension = MeshDimension.normalize(dimension);
    }
}
