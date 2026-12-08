package com.servermesh.paper.block;

import org.bukkit.GameMode;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Bed;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BlockBreakRulesTest {
    @Test
    void nativeModeMustMatchAuthoritativeDropPolicy() {
        assertTrue(BlockBreakRules.nativeModeMatches(GameMode.CREATIVE, false));
        assertFalse(BlockBreakRules.nativeModeMatches(GameMode.CREATIVE, true));
        assertTrue(BlockBreakRules.nativeModeMatches(GameMode.SURVIVAL, true));
        assertFalse(BlockBreakRules.nativeModeMatches(GameMode.SURVIVAL, false));
        assertTrue(BlockBreakRules.nativeModeMatches(GameMode.ADVENTURE, true));
        assertFalse(BlockBreakRules.nativeModeMatches(GameMode.SPECTATOR, false));
        assertFalse(BlockBreakRules.nativeModeMatches(GameMode.SPECTATOR, true));
    }

    @Test
    void eitherClickedHalfResolvesToOneCanonicalLootSource() {
        assertTrue(BlockBreakRules.clickedLootHalf(Bisected.Half.BOTTOM));
        assertFalse(BlockBreakRules.clickedLootHalf(Bisected.Half.TOP));
        assertTrue(BlockBreakRules.clickedLootHalf(Bed.Part.HEAD));
        assertFalse(BlockBreakRules.clickedLootHalf(Bed.Part.FOOT));
    }

    @Test
    void survivalCapturesLootBeforeEitherHalfAndDropsOnlyOnce() {
        var trace = new ArrayList<String>();
        assertTrue(BlockBreakRules.removePair(true, () -> {
            trace.add("capture");
            return List.of("door");
        }, () -> trace.add("secondary"), () -> true,
                () -> trace.add("primary"), () -> true, item -> trace.add("drop:" + item)));
        assertEquals(List.of("capture", "secondary", "primary", "drop:door"), trace);
    }

    @Test
    void creativeRemovesBothHalvesWithoutCapturingOrSpawningLoot() {
        var trace = new ArrayList<String>();
        assertTrue(BlockBreakRules.<String>removePair(false, () -> {
            fail("creative must not calculate ordinary block loot");
            return List.of();
        }, () -> trace.add("secondary"), () -> true,
                () -> trace.add("primary"), () -> true, item -> fail("creative block dropped")));
        assertEquals(List.of("secondary", "primary"), trace);
    }

    @Test
    void partialRemovalCannotSpawnLoot() {
        var trace = new ArrayList<String>();
        assertFalse(BlockBreakRules.removePair(true, () -> List.of("door"),
                () -> trace.add("secondary"), () -> false,
                () -> fail("must stop before primary if secondary fails"), () -> false,
                item -> fail("must not spawn after failure")));
        assertEquals(List.of("secondary"), trace);
        assertFalse(BlockBreakRules.removePair(true, () -> List.of("door"),
                () -> {}, () -> true, () -> {}, () -> false, item -> fail("incomplete pair dropped")));
    }
}
