package com.servermesh.common.player;

import com.servermesh.common.world.MeshDimension;

import java.util.UUID;

/** Updates or removes non-authoritative shadow player state on a nearby shard. */
public record PlayerShadowUpdateRequest(
        UUID playerId,
        String dimension,
        String sourceShardId,
        String targetShardId,
        PlayerSnapshot snapshot,
        boolean remove,
        String reason
) {
    public PlayerShadowUpdateRequest(UUID playerId,
                                     String sourceShardId,
                                     String targetShardId,
                                     PlayerSnapshot snapshot,
                                     boolean remove,
                                     String reason) {
        this(playerId, snapshot == null ? MeshDimension.OVERWORLD : snapshot.dimension(), sourceShardId, targetShardId, snapshot, remove, reason);
    }

    public PlayerShadowUpdateRequest {
        dimension = MeshDimension.normalize(dimension);
    }
}
