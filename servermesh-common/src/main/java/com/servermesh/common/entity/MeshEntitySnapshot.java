package com.servermesh.common.entity;

import com.servermesh.common.world.MeshDimension;

/**
 * Semantic entity state produced by a shard and materialized by the gateway.
 */
public record MeshEntitySnapshot(
        String entityId,
        String shardId,
        String dimension,
        String type,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        String customName,
        /** Optional block state/material carried by block-like entities such as minecraft:falling_block. */
        String blockState,
        /** Optional item material carried by dropped item entities. */
        String item,
        /** Optional item amount carried by dropped item entities. */
        int itemAmount,
        /** Optional Paper/Bukkit serialized ItemStack payload for dropped item entities. */
        String itemStackData,
        /** Authoritative entity velocity. */
        double velocityX,
        double velocityY,
        double velocityZ
) {
    public MeshEntitySnapshot {
        dimension = MeshDimension.normalize(dimension);
        if (item != null && item.isBlank()) {
            item = null;
        }
        if (itemStackData != null && itemStackData.isBlank()) {
            itemStackData = null;
        }
        if (itemAmount < 0) {
            itemAmount = 0;
        }
        if (!Double.isFinite(velocityX)) {
            velocityX = 0.0D;
        }
        if (!Double.isFinite(velocityY)) {
            velocityY = 0.0D;
        }
        if (!Double.isFinite(velocityZ)) {
            velocityZ = 0.0D;
        }
    }

    public MeshEntitySnapshot(
            String entityId,
            String shardId,
            String type,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String customName,
            String blockState,
            String item,
            int itemAmount,
            String itemStackData,
            double velocityX,
            double velocityY,
            double velocityZ
    ) {
        this(entityId, shardId, MeshDimension.OVERWORLD, type, x, y, z, yaw, pitch, customName, blockState, item, itemAmount, itemStackData, velocityX, velocityY, velocityZ);
    }

    public MeshEntitySnapshot(
            String entityId,
            String shardId,
            String type,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String customName,
            String blockState,
            String item,
            int itemAmount,
            double velocityX,
            double velocityY,
            double velocityZ
    ) {
        this(entityId, shardId, MeshDimension.OVERWORLD, type, x, y, z, yaw, pitch, customName, blockState, item, itemAmount, null, velocityX, velocityY, velocityZ);
    }

    public MeshEntitySnapshot(
            String entityId,
            String shardId,
            String type,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String customName,
            String blockState,
            String item,
            int itemAmount
    ) {
        this(entityId, shardId, MeshDimension.OVERWORLD, type, x, y, z, yaw, pitch, customName, blockState, item, itemAmount, null, 0.0D, 0.0D, 0.0D);
    }

    public MeshEntitySnapshot(
            String entityId,
            String shardId,
            String type,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String customName,
            String blockState
    ) {
        this(entityId, shardId, MeshDimension.OVERWORLD, type, x, y, z, yaw, pitch, customName, blockState, null, 0, null, 0.0D, 0.0D, 0.0D);
    }

    public MeshEntitySnapshot(
            String entityId,
            String shardId,
            String type,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String customName
    ) {
        this(entityId, shardId, MeshDimension.OVERWORLD, type, x, y, z, yaw, pitch, customName, null, null, 0, null, 0.0D, 0.0D, 0.0D);
    }
    public MeshEntitySnapshot(
            String entityId,
            String shardId,
            String dimension,
            String type,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String customName,
            String blockState
    ) {
        this(entityId, shardId, dimension, type, x, y, z, yaw, pitch, customName, blockState, null, 0, null, 0.0D, 0.0D, 0.0D);
    }

    public MeshEntitySnapshot(
            String entityId,
            String shardId,
            String dimension,
            String type,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            String customName
    ) {
        this(entityId, shardId, dimension, type, x, y, z, yaw, pitch, customName, null, null, 0, null, 0.0D, 0.0D, 0.0D);
    }

}
