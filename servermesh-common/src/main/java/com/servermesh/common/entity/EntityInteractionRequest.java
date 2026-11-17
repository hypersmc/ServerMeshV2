package com.servermesh.common.entity;

import com.servermesh.common.world.MeshDimension;

import java.util.UUID;

/** Gateway-to-shard request for an authoritative entity interaction. */
public record EntityInteractionRequest(
        UUID playerId,
        long sequence,
        String action,
        String dimension,
        String entityId,
        double playerX,
        double playerY,
        double playerZ,
        boolean sneaking,
        String hand,
        double targetX,
        double targetY,
        double targetZ
) {
    public static final String ATTACK = "ATTACK";
    public static final String INTERACT = "INTERACT";
    public static final String INTERACT_AT = "INTERACT_AT";
    /** Gateway-local item pickup intent. Paper removes the authoritative item entity. */
    public static final String PICKUP = "PICKUP";

    public EntityInteractionRequest(UUID playerId,
                                    long sequence,
                                    String action,
                                    String entityId,
                                    double playerX,
                                    double playerY,
                                    double playerZ,
                                    boolean sneaking,
                                    String hand,
                                    double targetX,
                                    double targetY,
                                    double targetZ) {
        this(playerId, sequence, action, MeshDimension.OVERWORLD, entityId, playerX, playerY, playerZ, sneaking, hand, targetX, targetY, targetZ);
    }

    public EntityInteractionRequest {
        dimension = MeshDimension.normalize(dimension);
    }
}
