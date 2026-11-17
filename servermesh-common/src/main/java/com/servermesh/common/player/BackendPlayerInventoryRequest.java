package com.servermesh.common.player;

import java.util.UUID;

/** Requests the current inventory of one verified real backend Paper player. */
public record BackendPlayerInventoryRequest(
        UUID playerId,
        String sessionId,
        boolean closeOpenContainer
) {
    public BackendPlayerInventoryRequest {
        sessionId = sessionId == null ? "" : sessionId.trim();
    }

    public BackendPlayerInventoryRequest(UUID playerId, String sessionId) {
        this(playerId, sessionId, false);
    }
}
