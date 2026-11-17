package com.servermesh.common.blockentity;

/** Stable durability metadata shared between Paper and the Minestom gateway. */
public final class DurabilityItemData {
    public static final String DAMAGE_FIELD = "damage";
    public static final String MAX_DAMAGE_FIELD = "max_damage";

    private DurabilityItemData() {
    }

    public static String encode(int damage, int maxDamage) {
        int safeDamage = Math.max(0, damage);
        String value = DAMAGE_FIELD + "=" + safeDamage;
        return maxDamage > 0 ? value + ";" + MAX_DAMAGE_FIELD + "=" + maxDamage : value;
    }

    public static int damage(String itemData) {
        return nonNegativeInt(PotionItemData.fieldValue(itemData, DAMAGE_FIELD), -1);
    }

    public static int maxDamage(String itemData) {
        return nonNegativeInt(PotionItemData.fieldValue(itemData, MAX_DAMAGE_FIELD), -1);
    }

    public static boolean hasDamage(String itemData) {
        return damage(itemData) >= 0;
    }

    private static int nonNegativeInt(String value, int fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Math.max(0, Integer.parseInt(value.trim()));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }
}
