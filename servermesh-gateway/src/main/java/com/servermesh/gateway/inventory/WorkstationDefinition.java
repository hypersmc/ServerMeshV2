package com.servermesh.gateway.inventory;

import net.minestom.server.inventory.InventoryType;

import java.util.Arrays;
import java.util.Locale;

/**
 * Slot contract for transient workstation GUIs.
 *
 * These blocks do not persist item contents in the world. They are per-player
 * work windows with Paper-authoritative recipe/result evaluation. Keep their
 * slot maps explicit so they do not get treated like block entity containers.
 */
public enum WorkstationDefinition {
    CRAFTING_TABLE("minecraft:crafting_table", inventoryType("CRAFTING", inventoryType("WINDOW_3X3", InventoryType.CHEST_1_ROW)), 10, new int[]{1,2,3,4,5,6,7,8,9}, new int[]{0}, "Crafting"),
    STONECUTTER("minecraft:stonecutter", inventoryType("STONE_CUTTER", InventoryType.CHEST_1_ROW), 2, new int[]{0}, new int[]{1}, "Stonecutter"),
    SMITHING_TABLE("minecraft:smithing_table", inventoryType("SMITHING", InventoryType.CHEST_1_ROW), 4, new int[]{0,1,2}, new int[]{3}, "Smithing Table"),
    CARTOGRAPHY_TABLE("minecraft:cartography_table", inventoryType("CARTOGRAPHY", InventoryType.CHEST_1_ROW), 3, new int[]{0,1}, new int[]{2}, "Cartography Table"),
    GRINDSTONE("minecraft:grindstone", inventoryType("GRINDSTONE", InventoryType.CHEST_1_ROW), 3, new int[]{0,1}, new int[]{2}, "Grindstone"),
    BEACON("minecraft:beacon", inventoryType("BEACON", InventoryType.CHEST_1_ROW), 1, new int[]{0}, new int[0], "Beacon"),
    ENCHANTING_TABLE("minecraft:enchanting_table", inventoryType("ENCHANTMENT", InventoryType.CHEST_1_ROW), 2, new int[]{0,1}, new int[0], "Enchanting"),
    ANVIL("minecraft:anvil", inventoryType("ANVIL", InventoryType.CHEST_1_ROW), 3, new int[]{0,1}, new int[]{2}, "Repair & Name"),
    CHIPPED_ANVIL("minecraft:chipped_anvil", inventoryType("ANVIL", InventoryType.CHEST_1_ROW), 3, new int[]{0,1}, new int[]{2}, "Repair & Name"),
    DAMAGED_ANVIL("minecraft:damaged_anvil", inventoryType("ANVIL", InventoryType.CHEST_1_ROW), 3, new int[]{0,1}, new int[]{2}, "Repair & Name"),
    LOOM("minecraft:loom", inventoryType("LOOM", InventoryType.CHEST_1_ROW), 4, new int[]{0,1,2}, new int[]{3}, "Loom");

    private final String blockKey;
    private final InventoryType inventoryType;
    private final int inventorySize;
    private final int[] inputSlots;
    private final int[] resultSlots;
    private final String title;

    WorkstationDefinition(String blockKey, InventoryType inventoryType, int inventorySize, int[] inputSlots, int[] resultSlots, String title) {
        this.blockKey = blockKey;
        this.inventoryType = inventoryType;
        this.inventorySize = inventorySize;
        this.inputSlots = inputSlots;
        this.resultSlots = resultSlots;
        this.title = title;
    }

    public String blockKey() {
        return blockKey;
    }

    public InventoryType inventoryType() {
        return inventoryType;
    }

    public int inventorySize() {
        return inventorySize;
    }

    public int[] inputSlots() {
        return inputSlots.clone();
    }

    public int[] resultSlots() {
        return resultSlots.clone();
    }

    public String title() {
        return title;
    }

    public boolean isInputSlot(int slot) {
        for (int input : inputSlots) {
            if (input == slot) {
                return true;
            }
        }
        return false;
    }

    public boolean isResultSlot(int slot) {
        for (int result : resultSlots) {
            if (result == slot) {
                return true;
            }
        }
        return false;
    }

    public int firstResultSlot() {
        return resultSlots.length == 0 ? -1 : resultSlots[0];
    }

    public boolean isAnvilFamily() {
        return this == ANVIL || this == CHIPPED_ANVIL || this == DAMAGED_ANVIL;
    }

    public static WorkstationDefinition forBlockKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.toLowerCase(Locale.ROOT);
        return Arrays.stream(values())
                .filter(definition -> definition.blockKey.equals(normalized))
                .findFirst()
                .orElse(null);
    }

    private static InventoryType inventoryType(String name, InventoryType fallback) {
        try {
            return InventoryType.valueOf(name);
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
