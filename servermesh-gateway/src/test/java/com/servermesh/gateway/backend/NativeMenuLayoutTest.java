package com.servermesh.gateway.backend;

import org.geysermc.mcprotocollib.protocol.data.game.inventory.ContainerType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class NativeMenuLayoutTest {
    @Test void crafterPreviewIsNotPartOfPlayerInventory() {
        assertEquals(9, NativeMenuLayout.playerInventoryOffset(ContainerType.CRAFTER_3x3.ordinal(), 46));
        assertEquals(-1, NativeMenuLayout.playerInventoryOffset(ContainerType.CRAFTER_3x3.ordinal(), 45));
    }
    @Test void normalAndPlayerlessMenuLayouts() {
        assertEquals(27, NativeMenuLayout.playerInventoryOffset(ContainerType.GENERIC_9X3.ordinal(), 63));
        assertEquals(-1, NativeMenuLayout.playerInventoryOffset(ContainerType.LECTERN.ordinal(), 1));
    }
}
