package com.servermesh.common.entity;

import com.servermesh.common.world.MeshDimension;

public record EntityStreamRequest(
        String dimension,
        double centerX,
        double centerY,
        double centerZ,
        double radiusBlocks
) {
    public EntityStreamRequest(double centerX, double centerY, double centerZ, double radiusBlocks) {
        this(MeshDimension.OVERWORLD, centerX, centerY, centerZ, radiusBlocks);
    }

    public EntityStreamRequest {
        dimension = MeshDimension.normalize(dimension);
    }
}
