package com.servermesh.common.routing;

/** Inclusive block-coordinate bounds for a statically owned mesh region. */
public record RegionBounds(
        int minX,
        int maxX,
        int minZ,
        int maxZ
) {
    public boolean containsBlock(double x, double z) {
        // Bounds are inclusive Minecraft block coordinates. Negative fractional positions such as
        // -0.7 occupy block -1 and must therefore belong to a maxX=-1 route.
        int blockX = (int) Math.floor(x);
        int blockZ = (int) Math.floor(z);
        return blockX >= minX && blockX <= maxX && blockZ >= minZ && blockZ <= maxZ;
    }

    /**
     * Returns true when the point is inside this region plus a small tolerance area.
     * The gateway uses this for authority hysteresis so players do not bounce between
     * two shards when standing directly on a border or when client prediction jitters.
     */
    public boolean containsBlockExpanded(double x, double z, double margin) {
        double safeMargin = Math.max(0.0D, margin);
        return x >= minX - safeMargin && x <= maxX + safeMargin
                && z >= minZ - safeMargin && z <= maxZ + safeMargin;
    }

    public boolean containsChunk(int chunkX, int chunkZ) {
        int minChunkX = Math.floorDiv(minX, 16);
        int maxChunkX = Math.floorDiv(maxX, 16);
        int minChunkZ = Math.floorDiv(minZ, 16);
        int maxChunkZ = Math.floorDiv(maxZ, 16);
        return chunkX >= minChunkX && chunkX <= maxChunkX && chunkZ >= minChunkZ && chunkZ <= maxChunkZ;
    }

    public boolean containsChunkCenter(int chunkX, int chunkZ) {
        int centerX = chunkX * 16 + 8;
        int centerZ = chunkZ * 16 + 8;
        return containsBlock(centerX, centerZ);
    }
}