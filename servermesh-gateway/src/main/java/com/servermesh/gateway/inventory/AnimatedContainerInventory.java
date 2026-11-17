package com.servermesh.gateway.inventory;

import net.kyori.adventure.text.Component;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryProperty;
import net.minestom.server.inventory.InventoryType;

/**
 * Paper-backed inventory window that exposes vanilla GUI property packets.
 *
 * Minestom keeps Inventory#sendProperty protected, which is good for normal
 * plugins but inconvenient for a gateway that receives property state from a
 * remote authoritative shard. This small subclass is the only place where the
 * gateway turns Paper-authored block-entity GUI state into client window
 * property packets.
 */
public final class AnimatedContainerInventory extends Inventory implements GatewayPropertyInventory {
    public AnimatedContainerInventory(InventoryType inventoryType, Component title) {
        super(inventoryType, title);
    }

    public AnimatedContainerInventory(InventoryType inventoryType, String title) {
        super(inventoryType, title);
    }

    @Override
    public void sendGuiProperty(InventoryProperty property, int value) {
        if (property == null) {
            return;
        }
        sendProperty(property, GatewayPropertyValues.clampShort(value));
    }

}
