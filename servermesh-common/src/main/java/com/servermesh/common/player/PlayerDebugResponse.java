package com.servermesh.common.player;

import java.util.List;

/** Full player authority/shadow/prepared state for one shard node. */
public record PlayerDebugResponse(
        String shardId,
        List<MeshPlayerSnapshot> authorityPlayers,
        List<MeshPlayerSnapshot> shadowPlayers,
        List<MeshPlayerSnapshot> preparedPlayers
) {}