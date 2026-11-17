package com.servermesh.common.blockentity;

/**
 * Minimal inventory item payload for a block entity snapshot.
 *
 * The item value is the namespaced Minecraft material key, for example
 * minecraft:oak_planks. itemStackData is an optional Paper/Bukkit serialized
 * ItemStack payload used by Paper shards to preserve item metadata; consumers
 * that cannot understand it can still use item/amount/displayName.
 *
 * itemData is a small ServerMesh-owned structured metadata string for cases
 * where the gateway must understand enough item state to render or route the
 * item correctly without decoding Bukkit internals. The first user is potion
 * contents for brewing stands, encoded as potion=minecraft:water,
 * potion=minecraft:awkward, etc.
 */
public record BlockEntityItemSnapshot(
        int slot,
        String item,
        int amount,
        String displayName,
        String itemStackData,
        String itemData
) {
    public BlockEntityItemSnapshot {
        item = item == null ? "minecraft:air" : item;
        amount = Math.max(0, amount);
        if (displayName != null && displayName.isBlank()) {
            displayName = null;
        }
        if (itemStackData != null && itemStackData.isBlank()) {
            itemStackData = null;
        }
        if (itemData != null && itemData.isBlank()) {
            itemData = null;
        }
    }

    public BlockEntityItemSnapshot(int slot, String item, int amount, String displayName, String itemStackData) {
        this(slot, item, amount, displayName, itemStackData, null);
    }

    public BlockEntityItemSnapshot(int slot, String item, int amount, String displayName) {
        this(slot, item, amount, displayName, null, null);
    }
}
