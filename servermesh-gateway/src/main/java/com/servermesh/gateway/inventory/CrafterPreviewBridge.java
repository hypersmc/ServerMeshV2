package com.servermesh.gateway.inventory;

import com.servermesh.common.blockentity.BlockEntityContainerSlots;

import net.minestom.server.entity.Player;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.item.ItemStack;
import net.minestom.server.network.packet.server.play.SetSlotPacket;

/**
 * Sends the crafter result preview through the protocol slot that vanilla clients render to the
 * right of the 3x3 crafter matrix.
 *
 * Minestom models {@code InventoryType.CRAFTER_3X3} as the nine writable matrix slots only. The
 * vanilla menu still contains a non-interactive preview slot, but it is not directly after those
 * nine storage slots on the wire: Mojang's crafter menu adds the player inventory first and adds
 * the preview at raw menu slot 45.
 *
 * Sending the preview to raw slot 9 corrupts the first player-inventory cell, which is exactly the
 * ghost/real-item bug this bridge exists to prevent. This bridge intentionally owns only the
 * client-only preview display slot: Paper computes the preview, the gateway converts it to a
 * Minestom item, and this class sends a SetSlot packet for the vanilla preview raw slot.
 */
public final class CrafterPreviewBridge {
    private static final int STATE_ID_DO_NOT_INCREMENT = 0;

    public void sendPreview(Player player, Inventory inventory, ItemStack preview) {
        if (player == null || inventory == null) {
            return;
        }
        ItemStack display = preview == null ? ItemStack.AIR : preview;
        player.sendPacket(new SetSlotPacket(
                inventory.getWindowId(),
                STATE_ID_DO_NOT_INCREMENT,
                (short) BlockEntityContainerSlots.CRAFTER_RESULT_PREVIEW_PROTOCOL_SLOT,
                display));
    }
}
