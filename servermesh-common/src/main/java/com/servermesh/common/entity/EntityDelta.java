package com.servermesh.common.entity;

import com.servermesh.common.world.MeshDimension;

/**
 * One-way shard -> gateway entity update used by the persistent transport.
 */
public record EntityDelta(
        String shardId,
        String dimension,
        long sequence,
        String action,
        String entityId,
        MeshEntitySnapshot snapshot,
        String reason,
        long timeMillis
) {
    public static final String UPSERT = "UPSERT";
    public static final String REMOVE = "REMOVE";

    public EntityDelta(String shardId,
                       long sequence,
                       String action,
                       String entityId,
                       MeshEntitySnapshot snapshot,
                       String reason,
                       long timeMillis) {
        this(shardId, snapshot == null ? MeshDimension.OVERWORLD : snapshot.dimension(), sequence, action, entityId, snapshot, reason, timeMillis);
    }

    public EntityDelta {
        dimension = MeshDimension.normalize(dimension);
    }

    public static EntityDelta upsert(String shardId, long sequence, MeshEntitySnapshot snapshot, String reason) {
        return new EntityDelta(
                shardId,
                snapshot == null ? MeshDimension.OVERWORLD : snapshot.dimension(),
                sequence,
                UPSERT,
                snapshot == null ? null : snapshot.entityId(),
                snapshot,
                reason,
                System.currentTimeMillis()
        );
    }

    public static EntityDelta remove(String shardId, long sequence, String entityId, String reason) {
        return new EntityDelta(shardId, MeshDimension.OVERWORLD, sequence, REMOVE, entityId, null, reason, System.currentTimeMillis());
    }

    public static EntityDelta remove(String shardId, String dimension, long sequence, String entityId, String reason) {
        return new EntityDelta(shardId, dimension, sequence, REMOVE, entityId, null, reason, System.currentTimeMillis());
    }
}
