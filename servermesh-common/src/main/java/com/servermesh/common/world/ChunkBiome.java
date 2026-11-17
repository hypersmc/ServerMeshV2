package com.servermesh.common.world;

/**
 * A semantic biome sample in block coordinates.
 *
 * Minecraft stores biomes at a coarser 4x4x4 granularity internally. ServerMesh keeps
 * the coordinates as world/block positions so the gateway can apply them to whichever
 * Minestom biome API is available without coupling the common protocol to Minestom.
 */
public record ChunkBiome(
        int blockX,
        int y,
        int blockZ,
        String biome
) {
    public ChunkBiome {
        biome = normalizeBiome(biome);
    }

    private static String normalizeBiome(String value) {
        if (value == null || value.isBlank()) {
            return "minecraft:plains";
        }
        String normalized = value.trim().toLowerCase();
        return normalized.contains(":") ? normalized : "minecraft:" + normalized;
    }
}
