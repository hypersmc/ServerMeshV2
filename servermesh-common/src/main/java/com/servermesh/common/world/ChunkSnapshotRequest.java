package com.servermesh.common.world;

public record ChunkSnapshotRequest(String dimension, int chunkX, int chunkZ) {
    public ChunkSnapshotRequest(int chunkX, int chunkZ) {
        this(MeshDimension.OVERWORLD, chunkX, chunkZ);
    }

    public ChunkSnapshotRequest {
        dimension = MeshDimension.normalize(dimension);
    }
}
