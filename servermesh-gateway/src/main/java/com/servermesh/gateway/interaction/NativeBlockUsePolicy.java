package com.servermesh.gateway.interaction;

import java.util.Set;

/** Narrow migration: retain the existing paired-block/prediction path for doors and gates. */
final class NativeBlockUsePolicy {
    private static final Set<String> UTILITY = Set.of("cake", "flower_pot", "jukebox", "lodestone",
            "note_block", "repeater", "comparator", "daylight_detector", "lever", "farmland",
            "bell", "campfire", "soul_campfire", "decorated_pot", "chiseled_bookshelf", "lectern");
    private static final Set<String> NATIVE_PLACEMENT = Set.of("hopper", "dispenser", "dropper",
            "observer", "piston", "sticky_piston", "crafter", "sponge", "wet_sponge",
            "repeater", "comparator", "redstone_wire", "daylight_detector", "redstone_lamp",
            "rail", "powered_rail", "detector_rail", "activator_rail");

    private NativeBlockUsePolicy() {}

    static boolean utility(String block, String held) {
        String key = vanillaPath(block);
        String item = vanillaPath(held);
        return UTILITY.contains(key) || key.endsWith("_candle_cake") || key.equals("candle_cake")
                || key.startsWith("potted_") || key.endsWith("_button")
                || (item.endsWith("_hoe") && Set.of("grass_block", "dirt", "dirt_path", "coarse_dirt", "rooted_dirt").contains(key));
    }

    static boolean placement(String held) {
        String key = vanillaPath(held);
        return NATIVE_PLACEMENT.contains(key) || key.endsWith("_stairs") || key.endsWith("_slab")
                || key.endsWith("_fence") || key.endsWith("_wall") || key.endsWith("_pressure_plate")
                || key.equals("redstone");
    }

    /** Keep paired legacy door/bed placement until its native path is separately validated. */
    static boolean sneakingPlacement(String held, boolean blockItem, boolean sneaking) {
        String key = vanillaPath(held);
        return sneaking && blockItem && !key.isEmpty() && !key.endsWith("_door") && !key.endsWith("_bed");
    }

    /** Do not turn a fallback off-hand packet into a second empty-hand toggle.
     * Permit explicit item-sensitive uses where a main-hand tool/item cannot
     * perform that same interaction, or where the main hand is empty.
     */
    static boolean offHandUtility(String clicked, String mainHeld, String offHeld) {
        String block = vanillaPath(clicked), main = vanillaPath(mainHeld), off = vanillaPath(offHeld);
        if (off.isEmpty()) return false;
        if (block.equals("bell") || block.equals("lever") || block.endsWith("_button")
                || block.equals("note_block") || block.equals("repeater") || block.equals("comparator")
                || block.equals("daylight_detector") || block.startsWith("potted_")) return false;
        if (block.equals("lodestone")) return off.equals("compass") && !main.equals("compass");
        if (block.equals("jukebox")) return off.startsWith("music_disc_") && !main.startsWith("music_disc_");
        if (off.endsWith("_hoe")) return !main.endsWith("_hoe") && utility(clicked, offHeld);
        if (block.equals("cake")) return (off.equals("candle") || off.endsWith("_candle"))
                && !(main.equals("candle") || main.endsWith("_candle"));
        // Other utilities can consume/eject items even with an empty hand.
        // Leave those on the established main-hand path until explicitly audited.
        return false;
    }

    static boolean local(String activeShard, String clickedOwner, String adjacentOwner) {
        return activeShard != null && !activeShard.isBlank() && activeShard.equals(clickedOwner)
                && activeShard.equals(adjacentOwner);
    }

    private static String vanillaPath(String key) {
        return key != null && key.startsWith("minecraft:") ? key.substring(10) : "";
    }
}
