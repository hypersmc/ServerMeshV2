package com.servermesh.common.player;

import java.util.UUID;

/** Requests an authoritative Paper API teleport for an active real backend player session. */
public record BackendPlayerTeleportRequest(
        UUID playerId,
        String sessionId,
        PlayerPose pose,
        String reason,
        long requestedAtMillis
) {
    public BackendPlayerTeleportRequest {
        sessionId = sessionId == null ? "" : sessionId.trim();
        reason = reason == null ? "" : reason.trim();
        requestedAtMillis = Math.max(0L, requestedAtMillis);
    }
}
