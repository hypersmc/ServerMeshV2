package com.servermesh.common.player;

import java.util.UUID;

/** Command submitted by the gateway-connected player to the authoritative Paper shard. */
public record PlayerCommandRequest(
        UUID playerId,
        String username,
        long sequence,
        String dimension,
        PlayerPose pose,
        String command
) {}
