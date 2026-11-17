package com.servermesh.common.entity;

public record EntityTransferResponse(
        boolean ok,
        String message,
        MeshEntitySnapshot snapshot
) {
    public static EntityTransferResponse ok(String message, MeshEntitySnapshot snapshot) {
        return new EntityTransferResponse(true, message, snapshot);
    }

    public static EntityTransferResponse fail(String message) {
        return new EntityTransferResponse(false, message, null);
    }
}