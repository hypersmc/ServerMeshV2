package com.servermesh.common.world;

public record PrewarmChunksRequest(
        String dimension,
        double centerX,
        double centerZ,
        int radiusChunks
) {
    public PrewarmChunksRequest(double centerX, double centerZ, int radiusChunks) {
        this(MeshDimension.OVERWORLD, centerX, centerZ, radiusChunks);
    }

    public PrewarmChunksRequest {
        dimension = MeshDimension.normalize(dimension);
    }
}
