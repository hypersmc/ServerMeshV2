package com.servermesh.common.player;

import java.util.UUID;

/** Requests the exact Paper-owned gameplay/lifecycle state for one active session. */
public record BackendPlayerStateRequest(UUID playerId, String sessionId) {
    public BackendPlayerStateRequest {
        sessionId = sessionId == null ? "" : sessionId.trim();
    }
}
