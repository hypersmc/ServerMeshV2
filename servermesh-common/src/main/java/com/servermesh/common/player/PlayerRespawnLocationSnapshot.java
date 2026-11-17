package com.servermesh.common.player;

/** Paper-owned bed/anchor/world respawn location. */
public record PlayerRespawnLocationSnapshot(
        String worldName,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        boolean forced
) {
    public PlayerRespawnLocationSnapshot {
        worldName = worldName == null ? "" : worldName.trim();
    }
}
