package com.servermesh.common.player;

/** Response from an authoritative shard after respawning a player. */
public record PlayerRespawnResponse(
        boolean ok,
        String message,
        MeshPlayerSnapshot snapshot
) {
    public static PlayerRespawnResponse ok(String message, MeshPlayerSnapshot snapshot) {
        return new PlayerRespawnResponse(true, message, snapshot);
    }

    public static PlayerRespawnResponse fail(String message) {
        return new PlayerRespawnResponse(false, message, null);
    }
}