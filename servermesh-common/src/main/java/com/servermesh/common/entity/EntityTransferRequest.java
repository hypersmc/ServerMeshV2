package com.servermesh.common.entity;

import com.servermesh.common.world.MeshDimension;

/**
 * Gateway-coordinated transfer of a semantic entity between shard authorities.
 */
public record EntityTransferRequest(
        String transferId,
        String entityId,
        String dimension,
        String sourceShardId,
        String targetShardId,
        MeshEntitySnapshot snapshot,
        String reason
) {
    public EntityTransferRequest(String transferId,
                                 String entityId,
                                 String sourceShardId,
                                 String targetShardId,
                                 MeshEntitySnapshot snapshot,
                                 String reason) {
        this(transferId, entityId, snapshot == null ? MeshDimension.OVERWORLD : snapshot.dimension(), sourceShardId, targetShardId, snapshot, reason);
    }

    public EntityTransferRequest {
        dimension = MeshDimension.normalize(dimension);
    }
}
