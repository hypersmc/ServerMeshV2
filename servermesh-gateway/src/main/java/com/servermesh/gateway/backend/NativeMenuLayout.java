package com.servermesh.gateway.backend;

import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerType;

/** The Crafter has a trailing preview slot after the 36 player-inventory slots. */
final class NativeMenuLayout {
    private NativeMenuLayout() {}
    static int playerInventoryOffset(int menuType, int slotCount) {
        if (menuType == ContainerType.CRAFTER_3x3.ordinal()) return slotCount == 46 ? 9 : -1;
        return slotCount < 36 ? -1 : slotCount - 36;
    }
}
