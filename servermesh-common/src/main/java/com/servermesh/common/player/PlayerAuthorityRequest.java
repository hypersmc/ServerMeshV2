package com.servermesh.common.player;

import com.servermesh.common.world.MeshDimension;

import java.util.UUID;

/** Request used by the gateway to prepare/promote/demote player authority on shards. */
public record PlayerAuthorityRequest(
        UUID playerId,
        String transferId,
        String dimension,
        String sourceShardId,
        String targetShardId,
        PlayerSnapshot snapshot,
        String reason
) {
    public PlayerAuthorityRequest(UUID playerId,
                                  String transferId,
                                  String sourceShardId,
                                  String targetShardId,
                                  PlayerSnapshot snapshot,
                                  String reason) {
        this(playerId, transferId, snapshot == null ? MeshDimension.OVERWORLD : snapshot.dimension(), sourceShardId, targetShardId, snapshot, reason);
    }

    public PlayerAuthorityRequest {
        dimension = MeshDimension.normalize(dimension);
    }
}
