package com.servermesh.gateway.inventory;

import net.minestom.server.inventory.InventoryProperty;

/** Exposes protected vanilla menu property packets from Minestom inventory subclasses. */
public interface GatewayPropertyInventory {
    void sendGuiProperty(InventoryProperty property, int value);
}
