package com.servermesh.common.world;

/**
 * Shard -> gateway live block update.
 *
 * Dimension is part of the delta identity. A Nether block delta must never be applied
 * to an overworld preview/chunk just because x/z match.
 */
public record BlockDelta(
        String shardId,
        String dimension,
        long sequence,
        int blockX,
        int y,
        int blockZ,
        String block,
        String reason,
        long createdAtMillis
) {
    public BlockDelta(String shardId, long sequence, int blockX, int y, int blockZ, String block, String reason, long createdAtMillis) {
        this(shardId, MeshDimension.OVERWORLD, sequence, blockX, y, blockZ, block, reason, createdAtMillis);
    }

    public BlockDelta {
        dimension = MeshDimension.normalize(dimension);
    }
}
