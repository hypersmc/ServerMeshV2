package com.servermesh.paper.block;

import org.bukkit.block.BlockFace;

/** Keep the authoritative fence-gate orientation consistent with vanilla use prediction. */
final class FenceGateInteraction {
    private FenceGateInteraction() {}

    static BlockFace facingAfterUse(BlockFace gateFacing, BlockFace playerFacing, boolean open) {
        return !open && gateFacing == playerFacing.getOppositeFace()
                ? playerFacing : gateFacing;
    }
}
