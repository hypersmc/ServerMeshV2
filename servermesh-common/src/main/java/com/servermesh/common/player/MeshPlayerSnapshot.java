package com.servermesh.common.player;

import com.servermesh.common.world.MeshDimension;

import java.util.UUID;

/**
 * Player state as exposed by a shard node for mesh visibility/debugging.
 */
public record MeshPlayerSnapshot(
        UUID playerId,
        String username,
        long sequence,
        String dimension,
        PlayerPose pose,
        boolean onGround,
        String authorityShardId,
        String storedOnShardId,
        String state,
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
        long updatedAtMillis
) {
    public MeshPlayerSnapshot(UUID playerId,
                              String username,
                              long sequence,
                              PlayerPose pose,
                              boolean onGround,
                              String authorityShardId,
                              String storedOnShardId,
                              String state,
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
                              long updatedAtMillis) {
        this(playerId, username, sequence, MeshDimension.OVERWORLD, pose, onGround, authorityShardId, storedOnShardId, state,
                health, maxHealth, food, saturation, absorption, armorPoints, armorToughness, gameMode, allowFlying,
                flying, experienceLevel, experienceProgress, alive, updatedAtMillis);
    }

    public MeshPlayerSnapshot(UUID playerId,
                              String username,
                              long sequence,
                              PlayerPose pose,
                              boolean onGround,
                              String authorityShardId,
                              String storedOnShardId,
                              String state,
                              double health,
                              int food,
                              boolean alive,
                              long updatedAtMillis) {
        this(playerId, username, sequence, MeshDimension.OVERWORLD, pose, onGround, authorityShardId, storedOnShardId, state,
                health, 20.0D, food, 5.0F, 0.0D, 0.0D, 0.0D,
                "survival", false, false, 0, 0.0F, alive, updatedAtMillis);
    }


    public MeshPlayerSnapshot(UUID playerId,
                              String username,
                              long sequence,
                              String dimension,
                              PlayerPose pose,
                              boolean onGround,
                              String authorityShardId,
                              String storedOnShardId,
                              String state,
                              double health,
                              int food,
                              boolean alive,
                              long updatedAtMillis) {
        this(playerId, username, sequence, dimension, pose, onGround, authorityShardId, storedOnShardId, state,
                health, 20.0D, food, 5.0F, 0.0D, 0.0D, 0.0D,
                "survival", false, false, 0, 0.0F, alive, updatedAtMillis);
    }

    public MeshPlayerSnapshot {
        dimension = MeshDimension.normalize(dimension);
    }
}
