package com.servermesh.gateway.backend;

import net.minestom.server.entity.GameMode;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;

import java.util.ArrayList;
import java.util.List;

/** Creative personal inventory owns its cursor on the client, not the backend. */
final class CreativePersonalInventory {
    private CreativePersonalInventory() {}

    static boolean clientOwnsCursor(GameMode mode, boolean paperMenuOpen, boolean gatewayMenuOpen) {
        return mode == GameMode.CREATIVE && !paperMenuOpen && !gatewayMenuOpen;
    }

    /** Preserve every authoritative slot and state ID without carrying a cursor. */
    static List<SetSlotPacket> slotCorrections(WindowItemsPacket content) {
        if (content.windowId() != 0) throw new IllegalArgumentException("expected player inventory");
        int count = Math.min(content.items().size(), 46);
        List<SetSlotPacket> result = new ArrayList<>(count);
        for (short slot = 0; slot < count; slot++) {
            result.add(new SetSlotPacket(0, content.stateId(), slot, content.items().get(slot)));
        }
        return result;
    }
}
