package com.servermesh.common.blockentity;

import com.servermesh.common.world.MeshDimension;

import java.util.List;

/**
 * Semantic snapshot for Minecraft block entities / tile entities.
 *
 * Dimension is part of the block entity identity. Two containers at the same
 * block position in different mesh dimensions must never share viewer/session state.
 */
public record BlockEntitySnapshot(
        String shardId,
        String dimension,
        int blockX,
        int blockY,
        int blockZ,
        String type,
        List<String> signLines,
        String textColor,
        boolean glowingText,
        String customName,
        int inventorySize,
        List<BlockEntityItemSnapshot> items,
        long updatedAtMillis,
        long revision,
        BlockEntityGuiState guiState
) {
    public BlockEntitySnapshot {
        dimension = MeshDimension.normalize(dimension);
        type = type == null ? "minecraft:unknown" : type;
        signLines = signLines == null ? List.of() : List.copyOf(signLines);
        textColor = textColor == null || textColor.isBlank() ? "black" : textColor;
        items = items == null ? List.of() : List.copyOf(items);
        inventorySize = Math.max(0, inventorySize);
        updatedAtMillis = updatedAtMillis <= 0L ? System.currentTimeMillis() : updatedAtMillis;
        revision = Math.max(0L, revision);
        guiState = guiState == null ? BlockEntityGuiState.EMPTY : guiState;
    }

    public BlockEntitySnapshot(
            String shardId,
            int blockX,
            int blockY,
            int blockZ,
            String type,
            List<String> signLines,
            String textColor,
            boolean glowingText,
            String customName,
            int inventorySize,
            List<BlockEntityItemSnapshot> items,
            long updatedAtMillis
    ) {
        this(shardId, MeshDimension.OVERWORLD, blockX, blockY, blockZ, type, signLines, textColor, glowingText, customName,
                inventorySize, items, updatedAtMillis, 0L, BlockEntityGuiState.EMPTY);
    }

    public BlockEntitySnapshot(
            String shardId,
            int blockX,
            int blockY,
            int blockZ,
            String type,
            List<String> signLines,
            String textColor,
            boolean glowingText,
            String customName,
            int inventorySize,
            List<BlockEntityItemSnapshot> items,
            long updatedAtMillis,
            long revision
    ) {
        this(shardId, MeshDimension.OVERWORLD, blockX, blockY, blockZ, type, signLines, textColor, glowingText, customName,
                inventorySize, items, updatedAtMillis, revision, BlockEntityGuiState.EMPTY);
    }

    public BlockEntitySnapshot(
            String shardId,
            int blockX,
            int blockY,
            int blockZ,
            String type,
            List<String> signLines,
            String textColor,
            boolean glowingText,
            String customName,
            int inventorySize,
            List<BlockEntityItemSnapshot> items,
            long updatedAtMillis,
            long revision,
            BlockEntityGuiState guiState
    ) {
        this(shardId, MeshDimension.OVERWORLD, blockX, blockY, blockZ, type, signLines, textColor, glowingText, customName,
                inventorySize, items, updatedAtMillis, revision, guiState);
    }

    public boolean hasSignTextData() {
        return type.endsWith("_sign") || type.endsWith("_wall_sign") || type.endsWith("_hanging_sign") || type.endsWith("_wall_hanging_sign");
    }

    public boolean hasContainerContents() {
        return inventorySize > 0
                || type.equals("minecraft:chest")
                || type.equals("minecraft:trapped_chest")
                || type.equals("minecraft:barrel")
                || type.equals("minecraft:furnace")
                || type.equals("minecraft:blast_furnace")
                || type.equals("minecraft:smoker")
                || type.equals("minecraft:brewing_stand")
                || type.equals("minecraft:ender_chest")
                || type.equals("minecraft:crafter");
    }
}
