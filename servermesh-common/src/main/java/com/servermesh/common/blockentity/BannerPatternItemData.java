package com.servermesh.common.blockentity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * ServerMesh-owned banner item metadata used when the gateway cannot decode a
 * Paper/Bukkit ItemStack payload. This keeps loom-created banner patterns
 * visible and round-trippable through the Minestom gateway.
 *
 * Encoded form inside BlockEntityItemSnapshot.itemData:
 * banner_patterns=minecraft:stripe_down:red,minecraft:creeper:lime
 */
public final class BannerPatternItemData {
    public static final String KEY = "banner_patterns=";

    private BannerPatternItemData() {
    }

    public record Layer(String patternKey, String colorKey) {
        public Layer {
            patternKey = normalizeNamespacedKey(patternKey);
            colorKey = normalizeColorKey(colorKey);
        }
    }

    public static boolean hasPatterns(String itemData) {
        return !layers(itemData).isEmpty();
    }

    public static String encodeLayers(List<Layer> layers) {
        if (layers == null || layers.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder(KEY);
        boolean wrote = false;
        for (Layer layer : layers) {
            if (layer == null || layer.patternKey() == null || layer.colorKey() == null) {
                continue;
            }
            if (wrote) {
                builder.append(',');
            }
            builder.append(layer.patternKey()).append(':').append(layer.colorKey());
            wrote = true;
        }
        return wrote ? builder.toString() : null;
    }

    public static List<Layer> layers(String itemData) {
        String encoded = value(itemData);
        if (encoded == null || encoded.isBlank()) {
            return List.of();
        }
        List<Layer> layers = new ArrayList<>();
        for (String part : encoded.split(",")) {
            if (part == null || part.isBlank()) {
                continue;
            }
            int split = part.lastIndexOf(':');
            if (split <= 0 || split >= part.length() - 1) {
                continue;
            }
            String pattern = normalizeNamespacedKey(part.substring(0, split));
            String color = normalizeColorKey(part.substring(split + 1));
            if (pattern != null && color != null) {
                layers.add(new Layer(pattern, color));
            }
        }
        return List.copyOf(layers);
    }

    public static String normalizeNamespacedKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        if (!normalized.contains(":")) {
            normalized = "minecraft:" + normalized;
        }
        return normalized;
    }

    public static String withoutNamespace(String key) {
        String normalized = normalizeNamespacedKey(key);
        if (normalized == null) {
            return null;
        }
        int idx = normalized.indexOf(':');
        return idx < 0 ? normalized : normalized.substring(idx + 1);
    }

    public static String normalizeColorKey(String color) {
        if (color == null || color.isBlank()) {
            return null;
        }
        String normalized = color.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("minecraft:")) {
            normalized = normalized.substring("minecraft:".length());
        }
        return normalized;
    }

    private static String value(String itemData) {
        if (itemData == null || itemData.isBlank()) {
            return null;
        }
        for (String part : itemData.split(";")) {
            if (part != null && part.startsWith(KEY)) {
                return part.substring(KEY.length());
            }
        }
        return null;
    }
}
