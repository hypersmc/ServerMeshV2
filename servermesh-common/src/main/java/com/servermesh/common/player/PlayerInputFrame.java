package com.servermesh.common.player;

import com.servermesh.common.world.MeshDimension;

import java.util.UUID;

/** First-pass authority payload. The pose fields stay top-level for compatibility; snapshot carries full player state. */
public record PlayerInputFrame(
        UUID playerId,
        long sequence,
        String dimension,
        PlayerPose pose,
        boolean onGround,
        PlayerSnapshot snapshot
) {
    public PlayerInputFrame(UUID playerId, long sequence, PlayerPose pose, boolean onGround, PlayerSnapshot snapshot) {
        this(playerId, sequence, snapshot == null ? MeshDimension.OVERWORLD : snapshot.dimension(), pose, onGround, snapshot);
    }

    public PlayerInputFrame(UUID playerId, long sequence, PlayerPose pose, boolean onGround) {
        this(playerId, sequence, MeshDimension.OVERWORLD, pose, onGround, null);
    }

    public PlayerInputFrame {
        dimension = MeshDimension.normalize(dimension);
    }
}
