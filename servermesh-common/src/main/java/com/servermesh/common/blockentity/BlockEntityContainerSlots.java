package com.servermesh.common.blockentity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Shared slot contract for block-entity container snapshots.
 *
 * The mesh protocol separates Paper-authoritative storage slots from client-only
 * display slots. This matters for blocks like the crafter: slots 0..8 are real
 * block inventory, while slot 9 is a read-only recipe preview/result display.
 * The preview must be sent to the client, but it must never participate in the
 * write-back content hash or be applied to Paper as storage.
 */
public final class BlockEntityContainerSlots {
    public static final int CRAFTER_STORAGE_SIZE = 9;

    /**
     * ServerMesh logical snapshot slot for the Paper-computed crafter preview.
     *
     * This is not the protocol/window slot. Vanilla's crafter menu keeps the nine
     * writable crafter slots at menu indices 0..8, then the player's inventory at
     * 9..44, and finally the non-interactive result preview at menu index 45. The
     * mesh snapshot keeps the preview next to the storage slots as logical slot 9
     * so it can be clearly excluded from Paper write-back.
     */
    public static final int CRAFTER_RESULT_PREVIEW_LOGICAL_SLOT = 9;

    /**
     * Raw menu slot that the vanilla client renders as the crafter result preview.
     * Do not use this as a ServerMesh storage/snapshot slot.
     */
    public static final int CRAFTER_RESULT_PREVIEW_PROTOCOL_SLOT = 45;

    /**
     * Backwards-compatible alias for the logical snapshot slot. Prefer the explicit
     * LOGICAL/PROTOCOL names in new code so this mistake cannot come back.
     */
    @Deprecated
    public static final int CRAFTER_RESULT_PREVIEW_SLOT = CRAFTER_RESULT_PREVIEW_LOGICAL_SLOT;

    public static final int ENDER_CHEST_SIZE = 27;

    private BlockEntityContainerSlots() {
    }

    public static boolean isCrafter(String blockType) {
        return "minecraft:crafter".equals(safeLower(blockType));
    }

    public static boolean isEnderChest(String blockType) {
        return "minecraft:ender_chest".equals(safeLower(blockType));
    }

    public static boolean isPlayerScopedContainer(String blockType) {
        return isEnderChest(blockType);
    }

    public static int storageSize(String blockType, int snapshotInventorySize) {
        if (isCrafter(blockType)) {
            return CRAFTER_STORAGE_SIZE;
        }
        if (isEnderChest(blockType)) {
            return ENDER_CHEST_SIZE;
        }
        return Math.max(0, snapshotInventorySize);
    }

    public static boolean isWritableStorageSlot(String blockType, int slot, int snapshotInventorySize) {
        return slot >= 0 && slot < storageSize(blockType, snapshotInventorySize);
    }

    public static boolean isReadOnlyDisplaySlot(String blockType, int slot) {
        return isCrafter(blockType) && slot == CRAFTER_RESULT_PREVIEW_LOGICAL_SLOT;
    }

    public static boolean isClientVisibleSlot(String blockType, int slot, int snapshotInventorySize, int clientWindowSize) {
        if (slot < 0 || slot >= clientWindowSize) {
            return false;
        }
        return isWritableStorageSlot(blockType, slot, snapshotInventorySize) || isReadOnlyDisplaySlot(blockType, slot);
    }

    public static boolean isClientReadOnlySlot(String blockType, int slot) {
        return isReadOnlyDisplaySlot(blockType, slot) || isCrafterProtocolPreviewSlot(blockType, slot);
    }

    public static boolean isCrafterProtocolPreviewSlot(String blockType, int rawMenuSlot) {
        return isCrafter(blockType) && rawMenuSlot == CRAFTER_RESULT_PREVIEW_PROTOCOL_SLOT;
    }

    public static List<BlockEntityItemSnapshot> writableItems(BlockEntitySnapshot snapshot) {
        if (snapshot == null || snapshot.items() == null || snapshot.items().isEmpty()) {
            return List.of();
        }
        List<BlockEntityItemSnapshot> writable = new ArrayList<>();
        for (BlockEntityItemSnapshot item : snapshot.items()) {
            if (item == null || item.amount() <= 0) {
                continue;
            }
            if (isWritableStorageSlot(snapshot.type(), item.slot(), snapshot.inventorySize())) {
                writable.add(item);
            }
        }
        return writable;
    }

    private static String safeLower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
