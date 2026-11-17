package com.servermesh.common.world;

import java.util.Locale;

/**
 * Canonical ServerMesh dimension identity.
 *
 * The mesh must route by dimension + position, not by x/z alone. Keep this class
 * dependency-free so it can be used by common protocol, gateway, demo node and
 * Paper adapter code without pulling in Bukkit or Minestom types.
 */
public final class MeshDimension {
    public static final String OVERWORLD = "minecraft:overworld";
    public static final String NETHER = "minecraft:the_nether";
    public static final String END = "minecraft:the_end";

    private MeshDimension() {
    }

    public static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return OVERWORLD;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        normalized = normalized.replace(' ', '_');
        return switch (normalized) {
            case "overworld", "minecraft:overworld", "normal", "world" -> OVERWORLD;
            case "nether", "the_nether", "minecraft:nether", "minecraft:the_nether", "world_nether", "dim-1" -> NETHER;
            case "end", "the_end", "minecraft:end", "minecraft:the_end", "world_the_end", "dim1" -> END;
            default -> normalized.contains(":") ? normalized : "minecraft:" + normalized;
        };
    }

    public static String inferFromWorldName(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return OVERWORLD;
        }
        String value = worldName.trim().toLowerCase(Locale.ROOT);
        if (value.equals("dim-1") || value.endsWith("_nether") || value.contains("nether")) {
            return NETHER;
        }
        if (value.equals("dim1") || value.endsWith("_the_end") || value.endsWith("_end") || value.contains("the_end")) {
            return END;
        }
        return OVERWORLD;
    }

    public static boolean isOverworld(String value) {
        return OVERWORLD.equals(normalize(value));
    }

    public static boolean isNether(String value) {
        return NETHER.equals(normalize(value));
    }

    public static boolean isEnd(String value) {
        return END.equals(normalize(value));
    }
}
