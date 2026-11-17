package com.servermesh.common.player;

import java.util.UUID;

/** Connection details for a private, ticketed backend Paper login. */
public record BackendPlayerSessionOpenResponse(
        boolean ok,
        String message,
        String shardId,
        String host,
        int port,
        String loginUsername,
        UUID playerId,
        String sessionId,
        long expiresAtMillis
) {
    public BackendPlayerSessionOpenResponse {
        message = message == null ? "" : message;
        shardId = shardId == null ? "" : shardId;
        host = host == null ? "" : host;
        loginUsername = loginUsername == null ? "" : loginUsername;
        sessionId = sessionId == null ? "" : sessionId;
    }

    public static BackendPlayerSessionOpenResponse ok(String message,
                                                      String shardId,
                                                      String host,
                                                      int port,
                                                      String loginUsername,
                                                      UUID playerId,
                                                      String sessionId,
                                                      long expiresAtMillis) {
        return new BackendPlayerSessionOpenResponse(true, message, shardId, host, port,
                loginUsername, playerId, sessionId, expiresAtMillis);
    }

    public static BackendPlayerSessionOpenResponse fail(String message, String shardId, UUID playerId, String sessionId) {
        return new BackendPlayerSessionOpenResponse(false, message, shardId, "", 0,
                "", playerId, sessionId, 0L);
    }
}
