package com.servermesh.common.player;

import java.util.UUID;

/** Requests closure of one private backend Paper player connection. */
public record BackendPlayerSessionCloseRequest(UUID playerId, String sessionId, String reason) {
    public BackendPlayerSessionCloseRequest {
        sessionId = sessionId == null ? "" : sessionId.trim();
        reason = reason == null || reason.isBlank() ? "gateway-backend-session-close" : reason.trim();
    }
}
