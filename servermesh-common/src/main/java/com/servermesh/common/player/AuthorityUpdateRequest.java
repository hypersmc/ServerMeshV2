package com.servermesh.common.player;

import java.util.UUID;

public record AuthorityUpdateRequest(
        UUID playerId,
        PlayerPose pose,
        String reason
) {}