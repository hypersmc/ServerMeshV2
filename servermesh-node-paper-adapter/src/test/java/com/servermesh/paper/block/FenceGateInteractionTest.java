package com.servermesh.paper.block;

import org.bukkit.block.BlockFace;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FenceGateInteractionTest {
    private static final BlockFace[] HORIZONTAL = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST
    };

    @Test
    void openingFromOppositeDirectionReversesFacing() {
        for (BlockFace facing : HORIZONTAL) {
            BlockFace playerFacing = facing.getOppositeFace();
            assertEquals(playerFacing, FenceGateInteraction.facingAfterUse(facing, playerFacing, false));
        }
    }

    @Test
    void openingFromSameOrPerpendicularDirectionPreservesFacing() {
        for (BlockFace facing : HORIZONTAL) {
            for (BlockFace playerFacing : HORIZONTAL) {
                if (playerFacing != facing.getOppositeFace()) {
                    assertEquals(facing, FenceGateInteraction.facingAfterUse(facing, playerFacing, false));
                }
            }
        }
    }

    @Test
    void closingNeverChangesFacing() {
        for (BlockFace facing : HORIZONTAL) {
            for (BlockFace playerFacing : HORIZONTAL) {
                assertEquals(facing, FenceGateInteraction.facingAfterUse(facing, playerFacing, true));
            }
        }
    }

    @Test
    void openingFromAlternatingSidesChangesFacingOnlyOnOpening() {
        BlockFace facing = BlockFace.NORTH;
        facing = FenceGateInteraction.facingAfterUse(facing, BlockFace.SOUTH, false);
        assertEquals(BlockFace.SOUTH, facing);
        facing = FenceGateInteraction.facingAfterUse(facing, BlockFace.NORTH, true);
        assertEquals(BlockFace.SOUTH, facing);
        facing = FenceGateInteraction.facingAfterUse(facing, BlockFace.NORTH, false);
        assertEquals(BlockFace.NORTH, facing);
    }
}
