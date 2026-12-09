package com.servermesh.gateway.interaction;

import java.util.Set;

/** Narrow migration: retain the existing paired-block/prediction path for doors and gates. */
final class NativeBlockUsePolicy {
    private static final Set<String> UTILITY = Set.of("cake", "flower_pot", "jukebox", "lodestone",
            "note_block", "repeater", "comparator", "daylight_detector", "lever", "farmland");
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
        return NATIVE_PLACEMENT.contains(key) || key.endsWith("_stairs") || key.endsWith("_pressure_plate")
                || key.equals("redstone");
    }

    static boolean local(String activeShard, String clickedOwner, String adjacentOwner) {
        return activeShard != null && !activeShard.isBlank() && activeShard.equals(clickedOwner)
                && activeShard.equals(adjacentOwner);
    }

    private static String vanillaPath(String key) {
        return key != null && key.startsWith("minecraft:") ? key.substring(10) : "";
    }
}
