package com.servermesh.common.workstation;

import com.servermesh.common.blockentity.BlockEntityItemSnapshot;

import java.util.List;

/**
 * Authoritative transient state for one open workstation window.
 *
 * Items contains both input slots and Paper-generated display/result slots.
 * The gateway writes only the input slots back in later requests.
 */
public record WorkstationSnapshot(
        String shardId,
        int blockX,
        int blockY,
        int blockZ,
        String blockType,
        int inventorySize,
        List<BlockEntityItemSnapshot> items,
        String selectedRecipeKey,
        List<WorkstationRecipeOption> recipeOptions,
        long updatedAtMillis,
        long revision,
        String guiData
) {
    public WorkstationSnapshot(
            String shardId,
            int blockX,
            int blockY,
            int blockZ,
            String blockType,
            int inventorySize,
            List<BlockEntityItemSnapshot> items,
            String selectedRecipeKey,
            List<WorkstationRecipeOption> recipeOptions,
            long updatedAtMillis,
            long revision) {
        this(shardId, blockX, blockY, blockZ, blockType, inventorySize, items, selectedRecipeKey,
                recipeOptions, updatedAtMillis, revision, null);
    }

    public WorkstationSnapshot {
        shardId = shardId == null ? "" : shardId;
        blockType = blockType == null ? "minecraft:air" : blockType;
        inventorySize = Math.max(0, inventorySize);
        items = items == null ? List.of() : List.copyOf(items);
        selectedRecipeKey = selectedRecipeKey == null || selectedRecipeKey.isBlank() ? null : selectedRecipeKey;
        recipeOptions = recipeOptions == null ? List.of() : List.copyOf(recipeOptions);
        updatedAtMillis = Math.max(0L, updatedAtMillis);
        revision = Math.max(0L, revision);
        guiData = guiData == null || guiData.isBlank() ? null : guiData;
    }
}
