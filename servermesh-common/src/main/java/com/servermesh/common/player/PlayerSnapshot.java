package com.servermesh.common.player;

import com.servermesh.common.world.MeshDimension;

import java.util.UUID;

/**
 * Semantic player state owned by the mesh and replicated to shard nodes.
 *
 * Dimension is explicit because one gateway player can eventually move between
 * mesh layers while keeping one vanilla client session.
 */
public record PlayerSnapshot(
        UUID playerId,
        String username,
        long sequence,
        String dimension,
        PlayerPose pose,
        boolean onGround,
        String authorityShardId,
        double health,
        double maxHealth,
        int food,
        float saturation,
        double absorption,
        double armorPoints,
        double armorToughness,
        String gameMode,
        boolean allowFlying,
        boolean flying,
        int experienceLevel,
        float experienceProgress,
        boolean alive,
        long sentAtMillis
) {
    public PlayerSnapshot(UUID playerId,
                          String username,
                          long sequence,
                          PlayerPose pose,
                          boolean onGround,
                          String authorityShardId,
                          double health,
                          double maxHealth,
                          int food,
                          float saturation,
                          double absorption,
                          double armorPoints,
                          double armorToughness,
                          String gameMode,
                          boolean allowFlying,
                          boolean flying,
                          int experienceLevel,
                          float experienceProgress,
                          boolean alive,
                          long sentAtMillis) {
        this(playerId, username, sequence, MeshDimension.OVERWORLD, pose, onGround, authorityShardId, health,
                maxHealth, food, saturation, absorption, armorPoints, armorToughness, gameMode, allowFlying,
                flying, experienceLevel, experienceProgress, alive, sentAtMillis);
    }

    public PlayerSnapshot(UUID playerId,
                          String username,
                          long sequence,
                          PlayerPose pose,
                          boolean onGround,
                          String authorityShardId,
                          double health,
                          int food,
                          boolean alive,
                          long sentAtMillis) {
        this(playerId, username, sequence, MeshDimension.OVERWORLD, pose, onGround, authorityShardId,
                health, 20.0D, food, 5.0F, 0.0D, 0.0D, 0.0D,
                "survival", false, false, 0, 0.0F, alive, sentAtMillis);
    }

    public PlayerSnapshot {
        dimension = MeshDimension.normalize(dimension);
    }
}
