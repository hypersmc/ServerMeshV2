package com.servermesh.common.world;

/** Chunk cache key that cannot collide across dimensions. */
public record DimensionedChunkKey(String dimension, int chunkX, int chunkZ) {
    public DimensionedChunkKey {
        dimension = MeshDimension.normalize(dimension);
    }

    public static DimensionedChunkKey overworld(int chunkX, int chunkZ) {
        return new DimensionedChunkKey(MeshDimension.OVERWORLD, chunkX, chunkZ);
    }

    public long packedPosition() {
        return (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);
    }
}
