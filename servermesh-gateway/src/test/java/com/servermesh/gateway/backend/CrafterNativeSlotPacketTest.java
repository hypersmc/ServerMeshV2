package com.servermesh.gateway.backend;

import net.minestom.server.network.packet.client.play.ClientWindowSlotStatePacket;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CrafterNativeSlotPacketTest {
    @Test void slotTogglePreservesSlotWindowAndState() {
        var disabled = PaperContainerPacketBridge.toBackend(new ClientWindowSlotStatePacket(4, 17, false));
        assertEquals(4, disabled.getSlotId());
        assertEquals(17, disabled.getContainerId());
        assertFalse(disabled.isNewState());
        var enabled = PaperContainerPacketBridge.toBackend(new ClientWindowSlotStatePacket(4, 17, true));
        assertTrue(enabled.isNewState());
    }
}
