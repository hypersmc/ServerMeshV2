package com.servermesh.common.blockentity;

import com.servermesh.common.world.MeshDimension;

/**
 * Live shard -> gateway update for block entity state.
 */
public record BlockEntityDelta(
        String shardId,
        String dimension,
        long sequence,
        String action,
        int blockX,
        int blockY,
        int blockZ,
        BlockEntitySnapshot snapshot,
        String reason,
        long createdAtMillis
) {
    public static final String UPSERT = "UPSERT";
    public static final String REMOVE = "REMOVE";

    public BlockEntityDelta(String shardId,
                            long sequence,
                            String action,
                            int blockX,
                            int blockY,
                            int blockZ,
                            BlockEntitySnapshot snapshot,
                            String reason,
                            long createdAtMillis) {
        this(shardId, snapshot == null ? MeshDimension.OVERWORLD : snapshot.dimension(), sequence, action,
                blockX, blockY, blockZ, snapshot, reason, createdAtMillis);
    }

    public BlockEntityDelta {
        dimension = MeshDimension.normalize(dimension);
        action = action == null || action.isBlank() ? UPSERT : action;
        reason = reason == null ? "unknown" : reason;
        createdAtMillis = createdAtMillis <= 0L ? System.currentTimeMillis() : createdAtMillis;
    }

    public static BlockEntityDelta upsert(String shardId, long sequence, BlockEntitySnapshot snapshot, String reason) {
        return new BlockEntityDelta(
                shardId,
                snapshot == null ? MeshDimension.OVERWORLD : snapshot.dimension(),
                sequence,
                UPSERT,
                snapshot == null ? 0 : snapshot.blockX(),
                snapshot == null ? 0 : snapshot.blockY(),
                snapshot == null ? 0 : snapshot.blockZ(),
                snapshot,
                reason,
                System.currentTimeMillis()
        );
    }

    public static BlockEntityDelta remove(String shardId, long sequence, int blockX, int blockY, int blockZ, String reason) {
        return new BlockEntityDelta(shardId, MeshDimension.OVERWORLD, sequence, REMOVE, blockX, blockY, blockZ, null, reason, System.currentTimeMillis());
    }

    public static BlockEntityDelta remove(String shardId, String dimension, long sequence, int blockX, int blockY, int blockZ, String reason) {
        return new BlockEntityDelta(shardId, dimension, sequence, REMOVE, blockX, blockY, blockZ, null, reason, System.currentTimeMillis());
    }

    public boolean isRemove() {
        return REMOVE.equalsIgnoreCase(action);
    }
}
