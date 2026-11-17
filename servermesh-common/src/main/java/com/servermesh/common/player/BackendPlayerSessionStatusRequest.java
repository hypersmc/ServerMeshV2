package com.servermesh.common.player;

import java.util.UUID;

/** Looks up the real Bukkit player created for a gateway-owned backend session. */
public record BackendPlayerSessionStatusRequest(UUID playerId, String sessionId) {
    public BackendPlayerSessionStatusRequest {
        sessionId = sessionId == null ? "" : sessionId.trim();
    }
}
