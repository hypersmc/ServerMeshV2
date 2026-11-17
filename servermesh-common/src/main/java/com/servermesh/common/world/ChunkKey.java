package com.servermesh.common.world;

public record ChunkKey(int chunkX, int chunkZ) {
    public long packed() {
        return (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);
    }
}