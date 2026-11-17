package com.servermesh.common.player;

import java.util.UUID;

/** Runtime proof that Paper currently exposes the backend connection as a real Bukkit Player. */
public record BackendPlayerSessionStatusResponse(
        boolean ok,
        String message,
        String shardId,
        UUID playerId,
        String username,
        String sessionId,
        boolean connected,
        boolean realBukkitPlayer,
        String bukkitClass,
        String world,
        double x,
        double y,
        double z,
        long joinedAtMillis
) {
    public BackendPlayerSessionStatusResponse {
        message = message == null ? "" : message;
        shardId = shardId == null ? "" : shardId;
        username = username == null ? "" : username;
        sessionId = sessionId == null ? "" : sessionId;
        bukkitClass = bukkitClass == null ? "" : bukkitClass;
        world = world == null ? "" : world;
    }

    public static BackendPlayerSessionStatusResponse missing(String message, String shardId, UUID playerId, String sessionId) {
        return new BackendPlayerSessionStatusResponse(false, message, shardId, playerId, "", sessionId,
                false, false, "", "", 0.0D, 0.0D, 0.0D, 0L);
    }
}
