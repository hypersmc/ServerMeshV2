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
    @Test void acceptsFullLocalCaptureAndRejectsLateOlderPhysicsState() {
        var captured = List.of(
                state("west",1,64,3,20,101,"minecraft:oak_stairs[half=top,shape=outer_left]"),
                state("west",0,64,3,21,101,"minecraft:oak_stairs[half=top,shape=straight]"),
                state("west",2,64,3,22,101,"minecraft:redstone_wire[power=0]"),
                state("west",1,63,3,23,101,"minecraft:stone"),
                state("west",1,65,3,24,101,"minecraft:air"),
                state("west",1,64,2,25,101,"minecraft:air"),
                state("west",1,64,4,26,101,"minecraft:air"));
        assertTrue(MutationDeltaReconciler.validate("west","minecraft:overworld",1,64,3,captured).isPresent());
        var fence = new BlockVersionFence(32,15000);
        for (var delta : captured) assertTrue(fence.accept(delta));
        assertFalse(fence.accept(state("west",1,64,3,19,100,"minecraft:oak_stairs[half=top,shape=straight]")));
        assertFalse(fence.accept(state("west",2,64,3,18,100,"minecraft:redstone_wire[power=15]")));
        assertTrue(fence.accept(state("west",2,64,3,27,102,"minecraft:redstone_wire[power=15]")));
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
