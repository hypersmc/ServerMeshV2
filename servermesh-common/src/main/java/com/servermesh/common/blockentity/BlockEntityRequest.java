package com.servermesh.common.blockentity;

import com.servermesh.common.world.MeshDimension;

import java.util.UUID;

/**
 * Gateway request for the authoritative block entity state at one block.
 */
public record BlockEntityRequest(
        UUID playerId,
        long clientSequence,
        String dimension,
        int blockX,
        int blockY,
        int blockZ
) {
    public BlockEntityRequest(UUID playerId, long clientSequence, int blockX, int blockY, int blockZ) {
        this(playerId, clientSequence, MeshDimension.OVERWORLD, blockX, blockY, blockZ);
    }

    public BlockEntityRequest {
        dimension = MeshDimension.normalize(dimension);
    }
}
