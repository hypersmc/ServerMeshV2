package com.servermesh.common.blockentity;

import java.util.Locale;

/**
 * Small ServerMesh-owned item metadata helpers.
 *
 * The mesh protocol intentionally does not depend on Bukkit or Minestom item
 * internals. For item types whose vanilla identity is not fully represented by
 * the material key, this class carries only the stable semantic data that the
 * gateway must understand. The first and currently most important case is potion
 * contents in brewing stands: a bare minecraft:potion is an uncraftable potion,
 * while a water/awkward potion is the same material with different component
 * state.
 */
public final class PotionItemData {
    public static final String POTION_FIELD = "potion";
    public static final String WATER = "minecraft:water";
    public static final String UNCRAFTABLE = "minecraft:uncraftable";

    private PotionItemData() {
    }

    public static String encodePotion(String potionKey) {
        String normalized = normalizeNamespacedKey(potionKey);
        return normalized == null ? null : POTION_FIELD + "=" + normalized;
    }

    public static String potionKey(String itemData) {
        return fieldValue(itemData, POTION_FIELD);
    }

    public static String normalizeNamespacedKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.contains(":") ? normalized : "minecraft:" + normalized;
    }


    public static boolean isUncraftablePotion(String potionKey) {
        String normalized = normalizeNamespacedKey(potionKey);
        return normalized != null && (UNCRAFTABLE.equals(normalized)
                || "minecraft:empty".equals(normalized)
                || "minecraft:none".equals(normalized));
    }

    public static String withoutNamespace(String namespacedKey) {
        String normalized = normalizeNamespacedKey(namespacedKey);
        if (normalized == null) {
            return null;
        }
        int colon = normalized.indexOf(':');
        return colon < 0 ? normalized : normalized.substring(colon + 1);
    }

    public static String fieldValue(String itemData, String key) {
        if (itemData == null || key == null || key.isBlank()) {
            return null;
        }
        String prefix = key + "=";
        for (String part : itemData.split(";")) {
            String trimmed = part.trim();
            if (trimmed.regionMatches(true, 0, prefix, 0, prefix.length())) {
                String value = trimmed.substring(prefix.length()).trim();
                return value.isBlank() ? null : value;
            }
        }
        return null;
    }
}
