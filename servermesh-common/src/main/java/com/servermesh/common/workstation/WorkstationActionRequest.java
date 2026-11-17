package com.servermesh.common.workstation;

import com.servermesh.common.blockentity.BlockEntityItemSnapshot;
import com.servermesh.common.world.MeshDimension;

import java.util.List;
import java.util.UUID;

/**
 * Per-player, transient workstation transaction/evaluation request.
 */
public record WorkstationActionRequest(
        UUID playerId,
        long sequence,
        String dimension,
        int blockX,
        int blockY,
        int blockZ,
        String blockType,
        String action,
        String selectedRecipeKey,
        List<BlockEntityItemSnapshot> items,
        String reason,
        String actionData
) {
    public static final String ACTION_EVALUATE = "evaluate";
    public static final String ACTION_TAKE_RESULT = "take_result";
    public static final String ACTION_BEACON_CONFIRM = "beacon_confirm";

    public WorkstationActionRequest(
            UUID playerId,
            long sequence,
            int blockX,
            int blockY,
            int blockZ,
            String blockType,
            String action,
            String selectedRecipeKey,
            List<BlockEntityItemSnapshot> items,
            String reason,
            String actionData) {
        this(playerId, sequence, MeshDimension.OVERWORLD, blockX, blockY, blockZ, blockType, action, selectedRecipeKey, items, reason, actionData);
    }

    public WorkstationActionRequest(
            UUID playerId,
            long sequence,
            int blockX,
            int blockY,
            int blockZ,
            String blockType,
            String action,
            String selectedRecipeKey,
            List<BlockEntityItemSnapshot> items,
            String reason) {
        this(playerId, sequence, MeshDimension.OVERWORLD, blockX, blockY, blockZ, blockType, action, selectedRecipeKey, items, reason, null);
    }

    public WorkstationActionRequest {
        dimension = MeshDimension.normalize(dimension);
        blockType = blockType == null ? "minecraft:air" : blockType;
        action = action == null || action.isBlank() ? ACTION_EVALUATE : action;
        selectedRecipeKey = selectedRecipeKey == null || selectedRecipeKey.isBlank() ? null : selectedRecipeKey;
        items = items == null ? List.of() : List.copyOf(items);
        reason = reason == null ? "" : reason;
        actionData = actionData == null || actionData.isBlank() ? null : actionData;
    }
}
