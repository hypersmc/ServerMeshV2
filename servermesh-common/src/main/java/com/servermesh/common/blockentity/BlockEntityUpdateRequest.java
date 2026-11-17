package com.servermesh.common.blockentity;

import com.servermesh.common.world.MeshDimension;

import java.util.List;
import java.util.UUID;

/**
 * Gateway -> shard request to replace the supported contents of a block entity.
 *
 * Dimension is explicit so container/window writes cannot cross-contaminate an
 * identical x/y/z in another mesh layer.
 */
public record BlockEntityUpdateRequest(
        UUID playerId,
        long clientSequence,
        String dimension,
        int blockX,
        int blockY,
        int blockZ,
        int inventorySize,
        List<BlockEntityItemSnapshot> items,
        String reason,
        long baseRevision,
        String baseContentHash,
        String updateContentHash,
        BlockEntityGuiState guiState
) {
    public BlockEntityUpdateRequest {
        dimension = MeshDimension.normalize(dimension);
        inventorySize = Math.max(0, inventorySize);
        items = items == null ? List.of() : List.copyOf(items);
        reason = reason == null || reason.isBlank() ? "gateway-container-sync" : reason;
        baseRevision = Math.max(0L, baseRevision);
        if (baseContentHash != null && baseContentHash.isBlank()) {
            baseContentHash = null;
        }
        if (updateContentHash != null && updateContentHash.isBlank()) {
            updateContentHash = null;
        }
        guiState = guiState == null ? BlockEntityGuiState.EMPTY : guiState;
    }

    public BlockEntityUpdateRequest(
            UUID playerId,
            long clientSequence,
            int blockX,
            int blockY,
            int blockZ,
            int inventorySize,
            List<BlockEntityItemSnapshot> items,
            String reason,
            long baseRevision,
            String baseContentHash,
            String updateContentHash,
            BlockEntityGuiState guiState
    ) {
        this(playerId, clientSequence, MeshDimension.OVERWORLD, blockX, blockY, blockZ, inventorySize, items, reason,
                baseRevision, baseContentHash, updateContentHash, guiState);
    }

    public BlockEntityUpdateRequest(
            UUID playerId,
            long clientSequence,
            int blockX,
            int blockY,
            int blockZ,
            int inventorySize,
            List<BlockEntityItemSnapshot> items,
            String reason,
            long baseRevision,
            String baseContentHash,
            String updateContentHash
    ) {
        this(playerId, clientSequence, MeshDimension.OVERWORLD, blockX, blockY, blockZ, inventorySize, items, reason,
                baseRevision, baseContentHash, updateContentHash, BlockEntityGuiState.EMPTY);
    }

    public BlockEntityUpdateRequest(
            UUID playerId,
            long clientSequence,
            int blockX,
            int blockY,
            int blockZ,
            int inventorySize,
            List<BlockEntityItemSnapshot> items,
            String reason,
            long baseRevision
    ) {
        this(playerId, clientSequence, MeshDimension.OVERWORLD, blockX, blockY, blockZ, inventorySize, items, reason, baseRevision, null, null, BlockEntityGuiState.EMPTY);
    }

    public BlockEntityUpdateRequest(
            UUID playerId,
            long clientSequence,
            int blockX,
            int blockY,
            int blockZ,
            int inventorySize,
            List<BlockEntityItemSnapshot> items,
            String reason
    ) {
        this(playerId, clientSequence, MeshDimension.OVERWORLD, blockX, blockY, blockZ, inventorySize, items, reason, 0L, null, null, BlockEntityGuiState.EMPTY);
    }
}
