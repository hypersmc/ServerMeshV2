package com.servermesh.common.entity;

/** Shard response after an entity interaction. */
public record EntityInteractionResponse(
        boolean ok,
        String message,
        boolean removed,
        MeshEntitySnapshot snapshot
) {
    public static EntityInteractionResponse ok(String message, MeshEntitySnapshot snapshot) {
        return new EntityInteractionResponse(true, message, false, snapshot);
    }

    public static EntityInteractionResponse removed(String message) {
        return new EntityInteractionResponse(true, message, true, null);
    }

    public static EntityInteractionResponse fail(String message) {
        return new EntityInteractionResponse(false, message, false, null);
    }
}