package com.servermesh.gateway.inventory;

import net.minestom.server.inventory.InventoryProperty;
import net.minestom.server.inventory.type.AnvilInventory;

/** ServerMesh anvil menu with access to vanilla property packets. */
public final class GatewayAnvilInventory extends AnvilInventory implements GatewayPropertyInventory {
    public GatewayAnvilInventory(String title) {
        super(title);
    }

    @Override
    public void sendGuiProperty(InventoryProperty property, int value) {
        if (property == null) {
            return;
        }
        sendProperty(property, GatewayPropertyValues.clampShort(value));
    }
}
