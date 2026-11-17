package com.servermesh.gateway.inventory;

import java.util.Locale;

/** Rules for vanilla-style inventory blocks that do not behave like rectangles. */
public final class SpecialGuiRules {
    private SpecialGuiRules() {
    }

    public static boolean isSpecialShiftContainer(String blockType) {
        String type = safeLower(blockType);
        return type.equals("minecraft:furnace")
                || type.equals("minecraft:blast_furnace")
                || type.equals("minecraft:smoker")
                || type.equals("minecraft:brewing_stand");
    }

    public static boolean isFurnaceFamily(String blockType) {
        String type = safeLower(blockType);
        return type.equals("minecraft:furnace")
                || type.equals("minecraft:blast_furnace")
                || type.equals("minecraft:smoker");
    }

    public static boolean isFurnaceOutputSlot(String blockType, int slot) {
        return isFurnaceFamily(blockType) && slot == 2;
    }

    public static int[] shiftDestinations(String blockType, String itemKey) {
        String type = safeLower(blockType);
        String key = safeLower(itemKey);
        if (isFurnaceFamily(type)) {
            if (isFuelItemKey(key)) {
                return new int[]{1};
            }
            return new int[]{0};
        }
        if (BrewingStandRules.isBrewingStand(type)) {
            return BrewingStandRules.shiftDestinations(key);
        }
        return new int[0];
    }

    public static boolean isFuelItemKey(String key) {
        String value = safeLower(key);
        return value.endsWith("coal")
                || value.equals("minecraft:charcoal")
                || value.equals("minecraft:lava_bucket")
                || value.equals("minecraft:blaze_rod")
                || value.equals("minecraft:bamboo")
                || value.equals("minecraft:dried_kelp_block")
                || value.equals("minecraft:coal_block")
                || value.equals("minecraft:stick")
                || value.endsWith("_planks")
                || value.endsWith("_log")
                || value.endsWith("_wood")
                || value.endsWith("_stem")
                || value.endsWith("_hyphae")
                || value.endsWith("_slab")
                || value.endsWith("_stairs")
                || value.endsWith("_fence")
                || value.endsWith("_fence_gate")
                || value.endsWith("_door")
                || value.endsWith("_trapdoor")
                || value.endsWith("_button")
                || value.endsWith("_pressure_plate")
                || value.endsWith("_sign")
                || value.endsWith("_hanging_sign")
                || value.equals("minecraft:crafting_table")
                || value.equals("minecraft:bookshelf")
                || value.equals("minecraft:chest")
                || value.equals("minecraft:trapped_chest")
                || value.equals("minecraft:barrel")
                || value.equals("minecraft:ladder")
                || value.equals("minecraft:bow")
                || value.equals("minecraft:fishing_rod");
    }

    private static String safeLower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}