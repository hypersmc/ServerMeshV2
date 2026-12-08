package com.servermesh.gateway.block;

import com.servermesh.common.world.BlockDelta;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DoorDeltaReconcilerTest {
    private static BlockDelta state(String shard, long seq, int x, int y, int z,
                                    String half, String open) {
        return new BlockDelta(shard, "minecraft:overworld", seq, x, y, z,
                "minecraft:oak_door[facing=north,half=" + half
                        + ",hinge=left,open=" + open + ",powered=false]",
                "mesh-door-interact-paired-" + half, 1L);
    }

    @Test
    void acceptsExactlyTwoMatchingAuthoritativeHalvesInUpperLowerOrder() {
        var lower = state("west", 109, 12, 64, 18, "lower", "true");
        var upper = state("west", 108, 12, 65, 18, "upper", "true");
        var correct = DoorDeltaReconciler.validate("west", "minecraft:overworld",
                12, 64, 18, List.of(lower, upper));
        assertTrue(correct.isPresent());
        assertEquals(List.of(upper, lower), correct.get(),
                "upper/lower must be sent in a consistent single Gateway tick");
    }

    @Test
    void rejectsWrongShardDimensionCoordinatesAndHalf() {
        var upper = state("west", 101, 2, 65, 3, "upper", "true");
        var lower = state("west", 102, 2, 64, 3, "lower", "true");
        assertTrue(DoorDeltaReconciler.validate("east", "minecraft:overworld",
                2, 64, 3, List.of(upper, lower)).isEmpty());
        assertTrue(DoorDeltaReconciler.validate("west", "minecraft:the_nether",
                2, 64, 3, List.of(upper, lower)).isEmpty());
        assertTrue(DoorDeltaReconciler.validate("west", "minecraft:overworld",
                2, 64, 4, List.of(upper, lower)).isEmpty());
        assertTrue(DoorDeltaReconciler.validate("west", "minecraft:overworld",
                2, 64, 3, List.of(upper, upper)).isEmpty());
        assertTrue(DoorDeltaReconciler.validate("west", "minecraft:overworld",
                2, 64, 3, List.of(upper)).isEmpty());
    }

    @Test
    void rejectsDoorHalvesWithDifferentOpenStateOrInvalidSequence() {
        var upper = state("west", 123, 2, 65, 3, "upper", "true");
        var closedLower = state("west", 124, 2, 64, 3, "lower", "false");
        assertTrue(DoorDeltaReconciler.validate("west", "minecraft:overworld",
                2, 64, 3, List.of(upper, closedLower)).isEmpty());
        var invalidSequence = state("west", 0, 2, 64, 3, "lower", "true");
        assertTrue(DoorDeltaReconciler.validate("west", "minecraft:overworld",
                2, 64, 3, List.of(upper, invalidSequence)).isEmpty());
        var noOpenState = new BlockDelta("west", "minecraft:overworld", 124, 2, 64, 3,
                "minecraft:oak_door[facing=north,half=lower]", "test", 1L);
        assertTrue(DoorDeltaReconciler.validate("west", "minecraft:overworld",
                2, 64, 3, List.of(upper, noOpenState)).isEmpty());
        var trapdoor = new BlockDelta("west", "minecraft:overworld", 124, 2, 64, 3,
                "minecraft:oak_trapdoor[facing=north,half=bottom,open=true]",
                "test", 1L);
        assertTrue(DoorDeltaReconciler.validate("west", "minecraft:overworld",
                2, 64, 3, List.of(upper, trapdoor)).isEmpty());
    }
}
