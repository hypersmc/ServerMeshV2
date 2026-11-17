package com.servermesh.gateway.inventory;

import java.util.Locale;

/**
 * Slot and item-role rules for the Paper-backed brewing stand GUI.
 *
 * Brewing stands are intentionally not treated as a furnace variant:
 * - slots 0..2 are both bottle input and potion result slots
 * - slot 3 is an ingredient slot
 * - slot 4 is blaze-powder fuel
 * - there is no output-only result slot to protect like a furnace
 */
public final class BrewingStandRules {
    public static final int BOTTLE_SLOT_0 = 0;
    public static final int BOTTLE_SLOT_1 = 1;
    public static final int BOTTLE_SLOT_2 = 2;
    public static final int INGREDIENT_SLOT = 3;
    public static final int FUEL_SLOT = 4;

    private static final int[] BOTTLE_SLOTS = {BOTTLE_SLOT_0, BOTTLE_SLOT_1, BOTTLE_SLOT_2};
    private static final int[] INGREDIENT_SLOTS = {INGREDIENT_SLOT};
    private static final int[] FUEL_SLOTS = {FUEL_SLOT};
    private static final int[] NO_SLOTS = {};

    private BrewingStandRules() {
    }

    public static boolean isBrewingStand(String blockType) {
        return "minecraft:brewing_stand".equals(safeLower(blockType));
    }

    public static boolean isBottleSlot(int slot) {
        return slot >= BOTTLE_SLOT_0 && slot <= BOTTLE_SLOT_2;
    }

    public static boolean isIngredientSlot(int slot) {
        return slot == INGREDIENT_SLOT;
    }

    public static boolean isFuelSlot(int slot) {
        return slot == FUEL_SLOT;
    }

    public static int[] shiftDestinations(String itemKey) {
        String key = safeLower(itemKey);
        if (isFuelItemKey(key)) {
            // Vanilla shift-click prefers the fuel slot for blaze powder. Players can still
            // manually put blaze powder in the ingredient slot when that is what they want.
            return FUEL_SLOTS;
        }
        if (isBottleItemKey(key)) {
            return BOTTLE_SLOTS;
        }
        if (isIngredientItemKey(key)) {
            return INGREDIENT_SLOTS;
        }
        return NO_SLOTS;
    }

    public static boolean acceptsItemInSlot(int slot, String itemKey) {
        String key = safeLower(itemKey);
        if (isBottleSlot(slot)) {
            return isBottleItemKey(key);
        }
        if (isIngredientSlot(slot)) {
            return isIngredientItemKey(key);
        }
        if (isFuelSlot(slot)) {
            return isFuelItemKey(key);
        }
        return false;
    }

    public static boolean isFuelItemKey(String key) {
        return "minecraft:blaze_powder".equals(safeLower(key));
    }

    public static boolean isBottleItemKey(String key) {
        String value = safeLower(key);
        return value.equals("minecraft:potion")
                || value.equals("minecraft:splash_potion")
                || value.equals("minecraft:lingering_potion")
                || value.equals("minecraft:glass_bottle");
    }

    public static boolean isIngredientItemKey(String key) {
        String value = safeLower(key);
        return value.equals("minecraft:nether_wart")
                || value.equals("minecraft:redstone")
                || value.equals("minecraft:glowstone_dust")
                || value.equals("minecraft:gunpowder")
                || value.equals("minecraft:dragon_breath")
                || value.equals("minecraft:fermented_spider_eye")
                || value.equals("minecraft:sugar")
                || value.equals("minecraft:rabbit_foot")
                || value.equals("minecraft:glistering_melon_slice")
                || value.equals("minecraft:spider_eye")
                || value.equals("minecraft:pufferfish")
                || value.equals("minecraft:magma_cream")
                || value.equals("minecraft:golden_carrot")
                || value.equals("minecraft:blaze_powder")
                || value.equals("minecraft:ghast_tear")
                || value.equals("minecraft:turtle_helmet")
                || value.equals("minecraft:phantom_membrane")
                || value.equals("minecraft:stone")
                || value.equals("minecraft:slime_block")
                || value.equals("minecraft:cobweb")
                || value.equals("minecraft:breeze_rod");
    }

    private static String safeLower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
