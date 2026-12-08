package com.servermesh.gateway.block;

import com.servermesh.common.world.BlockDelta;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MutationDeltaReconcilerTest {
    private static BlockDelta state(String shard, int x, int y, int z, long seq, long time, String block) {
        return new BlockDelta(shard, "minecraft:overworld", seq, x, y, z, block, "test", time);
    }
    @Test void acceptsTargetAndVerticalOrHorizontalStructure() {
        var base = state("west", 1, 64, 3, 10, 1, "minecraft:air");
        var upper = state("west", 1, 65, 3, 11, 1, "minecraft:air");
        var head = state("west", 2, 64, 3, 12, 1, "minecraft:red_bed");
        assertTrue(MutationDeltaReconciler.validate("west", "minecraft:overworld", 1,64,3,List.of(base)).isPresent());
        assertTrue(MutationDeltaReconciler.validate("west", "minecraft:overworld", 1,64,3,List.of(base,upper)).isPresent());
        assertTrue(MutationDeltaReconciler.validate("west", "minecraft:overworld", 1,64,3,List.of(base,head)).isPresent());
    }
    @Test void rejectsMissingTargetForeignShardAndUnrelatedCoordinate() {
        var base = state("west", 1,64,3,10,1,"minecraft:stone");
        var remote = state("west", 3,64,3,11,1,"minecraft:air");
        var foreign = state("east", 2,64,3,12,1,"minecraft:air");
        assertTrue(MutationDeltaReconciler.validate("west","minecraft:overworld",1,64,3,List.of(remote)).isEmpty());
        assertTrue(MutationDeltaReconciler.validate("west","minecraft:overworld",1,64,3,List.of(base,remote)).isEmpty());
        assertTrue(MutationDeltaReconciler.validate("west","minecraft:overworld",1,64,3,List.of(base,foreign)).isEmpty());
        assertTrue(MutationDeltaReconciler.validate("west","minecraft:the_nether",1,64,3,List.of(base)).isEmpty());
        assertTrue(MutationDeltaReconciler.validate("west","minecraft:overworld",1,64,3,List.of(base,base)).isEmpty());
    }
    @Test void rejectsOldDoorStateEvenAfterReplacementByAirAndAcceptsNewProcess() {
        var fence = new BlockVersionFence(32, 15000);
        var old = state("west",1,64,3,10,100,"minecraft:oak_door");
        var air = state("west",1,64,3,11,101,"minecraft:air");
        assertTrue(fence.accept(air));
        assertFalse(fence.accept(old));
        assertFalse(fence.accept(air));
        assertTrue(fence.accept(state("west",1,64,3,1,102,"minecraft:stone")));
        assertTrue(fence.accept(state("west",2,64,3,1,100,"minecraft:air")));
    }
}
