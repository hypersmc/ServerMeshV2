package com.servermesh.paper.block;

import org.bukkit.GameMode;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Bed;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Rules for native break admission and the legacy paired-block fallback. */
final class BlockBreakRules {
    private BlockBreakRules() {}

    static boolean nativeModeMatches(GameMode mode, boolean normalDrops) {
        return switch (mode) {
            case CREATIVE -> !normalDrops;
            case SURVIVAL, ADVENTURE -> normalDrops;
            case SPECTATOR -> false;
        };
    }

    static boolean clickedLootHalf(Bisected.Half half) {
        return half == Bisected.Half.BOTTOM;
    }

    static boolean clickedLootHalf(Bed.Part part) {
        return part == Bed.Part.HEAD;
    }

    /** Snapshot loot once, remove the secondary without physics, then remove the loot half.
     * Never emit an item if the structure removal was incomplete. */
    static <T> boolean removePair(boolean normalDrops, Supplier<List<T>> captureLoot,
                                  Runnable removeSecondary, BooleanSupplier secondaryRemoved,
                                  Runnable removeLootHalf, BooleanSupplier pairRemoved,
                                  Consumer<T> spawnDrop) {
        List<T> drops = normalDrops ? captureLoot.get() : List.of();
        removeSecondary.run();
        if (!secondaryRemoved.getAsBoolean()) return false;
        removeLootHalf.run();
        if (!pairRemoved.getAsBoolean()) return false;
        drops.forEach(spawnDrop);
        return true;
    }
}
