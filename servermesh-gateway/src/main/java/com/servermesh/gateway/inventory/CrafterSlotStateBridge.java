package com.servermesh.gateway.inventory;

import com.servermesh.common.blockentity.BlockEntityContainerSlots;
import com.servermesh.common.blockentity.BlockEntityGuiState;

import net.minestom.server.entity.Player;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.network.packet.server.play.WindowPropertyPacket;

/**
 * Applies the vanilla crafter container-data state to the open client window.
 *
 * Vanilla crafters have ten container-data entries: ids 0..8 are the disabled state of each
 * matrix slot (0 enabled, 1 disabled), and id 9 is the powered/triggered state. Minestom's
 * InventoryProperty enum does not expose crafter-specific entries on this API line, so this bridge
 * sends the raw WindowPropertyPacket values directly instead of mixing crafter behavior into the
 * generic furnace/brewing animation code.
 */
public final class CrafterSlotStateBridge {
    private static final short ENABLED = 0;
    private static final short DISABLED = 1;
    private static final short UNTRIGGERED = 0;
    private static final short TRIGGERED = 1;
    private static final short CRAFTER_TRIGGERED_PROPERTY = 9;

    public void sendState(Player player, Inventory inventory, BlockEntityGuiState state) {
        if (player == null || inventory == null) {
            return;
        }
        BlockEntityGuiState display = state == null ? BlockEntityGuiState.EMPTY : state;
        for (int slot = 0; slot < BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE; slot++) {
            sendProperty(player, inventory, slot, display.isCrafterSlotDisabled(slot) ? DISABLED : ENABLED);
        }
        sendProperty(player, inventory, CRAFTER_TRIGGERED_PROPERTY, display.crafterTriggered() ? TRIGGERED : UNTRIGGERED);
    }

    public void sendDisabledSlot(Player player, Inventory inventory, int slot, boolean disabled) {
        if (player == null || inventory == null || slot < 0 || slot >= BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE) {
            return;
        }
        sendProperty(player, inventory, slot, disabled ? DISABLED : ENABLED);
    }

    private void sendProperty(Player player, Inventory inventory, int property, short value) {
        player.sendPacket(new WindowPropertyPacket(
                inventory.getWindowId(),
                (short) property,
                value));
    }
}
