package com.servermesh.common.blockentity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Structured item metadata for enchanted items crossing the Paper <-> gateway boundary.
 *
 * The Bukkit ItemStack binary blob is useful for Paper round-trips, but the Minestom
 * gateway cannot decode it. This compact data contract carries the visible vanilla
 * enchantment components so enchanted-table/anvil results render as real enchanted
 * items and can be sent back to Paper without becoming plain items.
 */
public final class EnchantmentItemData {
    private static final String ENCHANTMENTS_PREFIX = "enchantments=";
    private static final String STORED_ENCHANTMENTS_PREFIX = "stored_enchantments=";

    private EnchantmentItemData() {
    }

    public record Entry(String key, int level) {
        public Entry {
            key = normalizeNamespacedKey(key);
            level = Math.max(1, level);
        }
    }

    public static String encodeEnchantments(List<Entry> entries) {
        return encodeList(ENCHANTMENTS_PREFIX, entries);
    }

    public static String encodeStoredEnchantments(List<Entry> entries) {
        return encodeList(STORED_ENCHANTMENTS_PREFIX, entries);
    }

    public static boolean hasEnchantments(String itemData) {
        return !enchantments(itemData).isEmpty();
    }

    public static boolean hasStoredEnchantments(String itemData) {
        return !storedEnchantments(itemData).isEmpty();
    }

    public static List<Entry> enchantments(String itemData) {
        return decodeList(valueFor(itemData, ENCHANTMENTS_PREFIX));
    }

    public static List<Entry> storedEnchantments(String itemData) {
        return decodeList(valueFor(itemData, STORED_ENCHANTMENTS_PREFIX));
    }

    public static String normalizeNamespacedKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        int minecraft = normalized.indexOf("minecraft:");
        if (minecraft >= 0) {
            normalized = normalized.substring(minecraft);
        }
        normalized = normalized.replace(' ', '_');
        return normalized.contains(":") ? normalized : "minecraft:" + normalized;
    }

    private static String encodeList(String prefix, List<Entry> entries) {
        if (entries == null || entries.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder(prefix);
        boolean wrote = false;
        for (Entry entry : entries) {
            if (entry == null || entry.key() == null || entry.key().isBlank()) {
                continue;
            }
            if (wrote) {
                builder.append(',');
            }
            builder.append(entry.key()).append('@').append(Math.max(1, entry.level()));
            wrote = true;
        }
        return wrote ? builder.toString() : null;
    }

    private static List<Entry> decodeList(String encoded) {
        List<Entry> entries = new ArrayList<>();
        if (encoded == null || encoded.isBlank()) {
            return entries;
        }
        for (String part : encoded.split(",")) {
            if (part == null || part.isBlank()) {
                continue;
            }
            int at = part.lastIndexOf('@');
            String key = at < 0 ? part : part.substring(0, at);
            int level = 1;
            if (at >= 0 && at + 1 < part.length()) {
                try {
                    level = Integer.parseInt(part.substring(at + 1));
                } catch (NumberFormatException ignored) {
                    level = 1;
                }
            }
            String normalized = normalizeNamespacedKey(key);
            if (normalized != null) {
                entries.add(new Entry(normalized, level));
            }
        }
        return entries;
    }

    private static String valueFor(String itemData, String prefix) {
        if (itemData == null || itemData.isBlank()) {
            return null;
        }
        for (String part : itemData.split(";")) {
            if (part != null && part.startsWith(prefix)) {
                return part.substring(prefix.length());
            }
        }
        return null;
    }
}
