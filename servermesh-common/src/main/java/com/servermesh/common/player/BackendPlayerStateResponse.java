package com.servermesh.common.player;

import java.util.UUID;

/** Gameplay/lifecycle state export used to seed and activate a prepared backend player. */
public record BackendPlayerStateResponse(
        boolean ok,
        String message,
        String shardId,
        UUID playerId,
        String sessionId,
        PlayerLifecycleSnapshot state
) {
    public BackendPlayerStateResponse {
        message = message == null ? "" : message;
        shardId = shardId == null ? "" : shardId;
        sessionId = sessionId == null ? "" : sessionId;
    }

    public static BackendPlayerStateResponse ok(String message,
                                                 String shardId,
                                                 UUID playerId,
                                                 String sessionId,
                                                 PlayerLifecycleSnapshot state) {
        return new BackendPlayerStateResponse(true, message, shardId, playerId, sessionId, state);
    }

    public static BackendPlayerStateResponse fail(String message,
                                                   String shardId,
                                                   UUID playerId,
                                                   String sessionId) {
        return new BackendPlayerStateResponse(false, message, shardId, playerId, sessionId, null);
    }
}
