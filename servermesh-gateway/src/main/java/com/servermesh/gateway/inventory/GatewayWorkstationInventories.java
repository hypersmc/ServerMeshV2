package com.servermesh.gateway.inventory;

import net.minestom.server.inventory.Inventory;

/** Factory for transient workstation windows. */
public final class GatewayWorkstationInventories {
    private GatewayWorkstationInventories() {
    }

    public static Inventory create(WorkstationDefinition definition) {
        if (definition == null) {
            return new AnimatedContainerInventory(net.minestom.server.inventory.InventoryType.CHEST_1_ROW, "Workstation");
        }
        return switch (definition) {
            case BEACON -> new GatewayBeaconInventory(definition.title());
            case ENCHANTING_TABLE -> new GatewayEnchantmentInventory(definition.title());
            case ANVIL, CHIPPED_ANVIL, DAMAGED_ANVIL -> new GatewayAnvilInventory(definition.title());
            default -> new AnimatedContainerInventory(definition.inventoryType(), definition.title());
        };
    }
}
