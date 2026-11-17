package com.servermesh.common.player;

import java.util.UUID;

/** Inventory export response used to seed and activate a prepared backend player. */
public record BackendPlayerInventoryResponse(
        boolean ok,
        String message,
        String shardId,
        UUID playerId,
        String sessionId,
        PlayerInventorySnapshot inventory
) {
    public BackendPlayerInventoryResponse {
        message = message == null ? "" : message;
        shardId = shardId == null ? "" : shardId;
        sessionId = sessionId == null ? "" : sessionId;
    }

    public static BackendPlayerInventoryResponse ok(String message,
                                                     String shardId,
                                                     UUID playerId,
                                                     String sessionId,
                                                     PlayerInventorySnapshot inventory) {
        return new BackendPlayerInventoryResponse(true, message, shardId, playerId, sessionId, inventory);
    }

    public static BackendPlayerInventoryResponse fail(String message,
                                                       String shardId,
                                                       UUID playerId,
                                                       String sessionId) {
        return new BackendPlayerInventoryResponse(false, message, shardId, playerId, sessionId, null);
    }
}
