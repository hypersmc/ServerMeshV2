package com.servermesh.common.player;

import com.servermesh.common.blockentity.BlockEntityItemSnapshot;

import java.util.List;

/**
 * Lossless Paper-owned player inventory state transferred between backend shards.
 *
 * Slots use the vanilla player-inventory mapping:
 * 0-8 hotbar, 9-35 main inventory, 36 boots, 37 leggings,
 * 38 chestplate, 39 helmet, and 40 offhand.
 */
public record PlayerInventorySnapshot(
        List<BlockEntityItemSnapshot> items,
        BlockEntityItemSnapshot cursorItem,
        int selectedHotbarSlot,
        long revision,
        long capturedAtMillis
) {
    public PlayerInventorySnapshot {
        items = items == null ? List.of() : List.copyOf(items);
        selectedHotbarSlot = Math.max(0, Math.min(8, selectedHotbarSlot));
        revision = Math.max(0L, revision);
        capturedAtMillis = Math.max(0L, capturedAtMillis);
    }

    public static PlayerInventorySnapshot empty() {
        return new PlayerInventorySnapshot(List.of(), null, 0, 0L, System.currentTimeMillis());
    }
}
