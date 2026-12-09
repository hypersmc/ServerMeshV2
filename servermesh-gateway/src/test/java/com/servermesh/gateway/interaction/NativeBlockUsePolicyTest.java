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
