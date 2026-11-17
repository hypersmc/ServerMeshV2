package com.servermesh.common.player;

import com.servermesh.common.world.MeshDimension;

import java.util.UUID;

/** Request to respawn a mesh-authoritative player on their owning shard. */
public record PlayerRespawnRequest(
        UUID playerId,
        String username,
        long sequence,
        String dimension,
        PlayerPose respawnPose,
        double health,
        double maxHealth,
        int food,
        float saturation,
        double absorption,
        String gameMode,
        boolean allowFlying,
        boolean flying,
        String reason
) {
    public PlayerRespawnRequest(UUID playerId,
                                String username,
                                long sequence,
                                PlayerPose respawnPose,
                                double health,
                                double maxHealth,
                                int food,
                                float saturation,
                                double absorption,
                                String gameMode,
                                boolean allowFlying,
                                boolean flying,
                                String reason) {
        this(playerId, username, sequence, MeshDimension.OVERWORLD, respawnPose, health, maxHealth, food, saturation,
                absorption, gameMode, allowFlying, flying, reason);
    }

    public PlayerRespawnRequest(UUID playerId,
                                String username,
                                long sequence,
                                PlayerPose respawnPose,
                                double health,
                                int food,
                                String reason) {
        this(playerId, username, sequence, MeshDimension.OVERWORLD, respawnPose, health, 20.0D, food, 5.0F, 0.0D,
                "survival", false, false, reason);
    }

    public PlayerRespawnRequest {
        dimension = MeshDimension.normalize(dimension);
    }
}
