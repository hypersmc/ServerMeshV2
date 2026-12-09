package com.servermesh.gateway.backend;

import net.minestom.server.entity.GameMode;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import org.junit.jupiter.api.Test;

import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CreativePersonalInventoryTest {
    @Test void onlyCreativePersonalMenuOwnsItsCursor() {
        assertTrue(CreativePersonalInventory.clientOwnsCursor(GameMode.CREATIVE, false, false));
        assertFalse(CreativePersonalInventory.clientOwnsCursor(GameMode.CREATIVE, true, false));
        assertFalse(CreativePersonalInventory.clientOwnsCursor(GameMode.CREATIVE, false, true));
        assertFalse(CreativePersonalInventory.clientOwnsCursor(GameMode.SURVIVAL, false, false));
        assertFalse(CreativePersonalInventory.clientOwnsCursor(GameMode.ADVENTURE, false, false));
    }

    @Test void fullCorrectionBecomesSlotOnlyPacketsWithOriginalStateId() {
        var item = ItemStack.of(Material.STONE);
        var content = new WindowItemsPacket(0, 17, List.of(ItemStack.AIR, item), ItemStack.AIR);
        var packets = CreativePersonalInventory.slotCorrections(content);
        assertEquals(2, packets.size());
        assertEquals(0, packets.getFirst().windowId());
        assertEquals(17, packets.getFirst().stateId());
        assertEquals(0, packets.getFirst().slot());
        assertEquals(ItemStack.AIR, packets.getFirst().itemStack());
        assertEquals(1, packets.getLast().slot());
        assertEquals(item, packets.getLast().itemStack());
    }

    @Test void otherMenusCannotBeConvertedAccidentally() {
        assertThrows(IllegalArgumentException.class, () -> CreativePersonalInventory.slotCorrections(
                new WindowItemsPacket(2, 1, List.of(ItemStack.AIR), ItemStack.AIR)));
    }
}
