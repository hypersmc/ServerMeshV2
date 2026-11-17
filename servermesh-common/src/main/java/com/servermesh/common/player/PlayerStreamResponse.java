package com.servermesh.common.player;

import com.servermesh.common.world.MeshDimension;

import java.util.List;

/** Nearby semantic player snapshots returned by one shard. */
public record PlayerStreamResponse(
        String shardId,
        String dimension,
        List<MeshPlayerSnapshot> players
) {
    public PlayerStreamResponse(String shardId, List<MeshPlayerSnapshot> players) {
        this(shardId, MeshDimension.OVERWORLD, players);
    }

    public PlayerStreamResponse {
        dimension = MeshDimension.normalize(dimension);
        players = players == null ? List.of() : List.copyOf(players);
    }
}
