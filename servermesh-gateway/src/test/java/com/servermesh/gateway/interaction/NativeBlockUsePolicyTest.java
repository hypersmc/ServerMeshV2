package com.servermesh.gateway.interaction;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeBlockUsePolicyTest {
    @Test void itemSensitiveBlocksUsePaperWithoutChangingPairedDoors() {
        assertTrue(NativeBlockUsePolicy.utility("minecraft:flower_pot", "minecraft:dandelion"));
        assertTrue(NativeBlockUsePolicy.utility("minecraft:potted_dandelion", ""));
        assertTrue(NativeBlockUsePolicy.utility("minecraft:grass_block", "minecraft:iron_hoe"));
        assertTrue(NativeBlockUsePolicy.utility("minecraft:cake", ""));
        assertTrue(NativeBlockUsePolicy.utility("minecraft:lever", ""));
        assertFalse(NativeBlockUsePolicy.utility("minecraft:oak_door", ""));
        assertFalse(NativeBlockUsePolicy.utility("minecraft:oak_fence_gate", ""));
    }

    @Test void extendedUtilitiesAndPlacementKeepPairedLegacyPaths() {
        for (String block : new String[]{"bell", "campfire", "soul_campfire", "decorated_pot", "chiseled_bookshelf", "lectern"})
            assertTrue(NativeBlockUsePolicy.utility("minecraft:" + block, ""));
        assertTrue(NativeBlockUsePolicy.placement("minecraft:oak_slab"));
        assertTrue(NativeBlockUsePolicy.placement("minecraft:oak_fence"));
        assertTrue(NativeBlockUsePolicy.placement("minecraft:cobblestone_wall"));
        assertTrue(NativeBlockUsePolicy.sneakingPlacement("minecraft:stone", true, true));
        assertFalse(NativeBlockUsePolicy.sneakingPlacement("minecraft:oak_door", true, true));
        assertFalse(NativeBlockUsePolicy.sneakingPlacement("minecraft:red_bed", true, true));
        assertFalse(NativeBlockUsePolicy.sneakingPlacement("minecraft:stick", false, true));
        assertFalse(NativeBlockUsePolicy.sneakingPlacement("minecraft:stone", true, false));
    }

    @Test void offHandOnlyRoutesExplicitItemSensitiveUses() {
        assertTrue(NativeBlockUsePolicy.offHandUtility("minecraft:grass_block", "", "minecraft:iron_hoe"));
        assertTrue(NativeBlockUsePolicy.offHandUtility("minecraft:lodestone", "minecraft:stone", "minecraft:compass"));
        assertTrue(NativeBlockUsePolicy.offHandUtility("minecraft:jukebox", "", "minecraft:music_disc_13"));
        assertFalse(NativeBlockUsePolicy.offHandUtility("minecraft:jukebox", "minecraft:music_disc_cat", "minecraft:music_disc_13"));
        assertFalse(NativeBlockUsePolicy.offHandUtility("minecraft:lever", "", "minecraft:stone"));
        assertFalse(NativeBlockUsePolicy.offHandUtility("minecraft:bell", "", ""));
        assertFalse(NativeBlockUsePolicy.offHandUtility("minecraft:grass_block", "minecraft:iron_hoe", "minecraft:stone_hoe"));
    }

    @Test void selectedPlacementAndBothSidesMustBeLocal() {
        assertTrue(NativeBlockUsePolicy.placement("minecraft:oak_stairs"));
        assertTrue(NativeBlockUsePolicy.placement("minecraft:hopper"));
        assertTrue(NativeBlockUsePolicy.placement("minecraft:sponge"));
        assertFalse(NativeBlockUsePolicy.placement("minecraft:oak_door"));
        assertTrue(NativeBlockUsePolicy.local("west", "west", "west"));
        assertFalse(NativeBlockUsePolicy.local("west", "west", "east"));
        assertFalse(NativeBlockUsePolicy.local(null, "west", "west"));
    }
}
