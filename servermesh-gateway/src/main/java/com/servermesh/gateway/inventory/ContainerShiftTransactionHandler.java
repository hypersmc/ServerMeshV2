package com.servermesh.gateway.inventory;

import com.servermesh.common.blockentity.BlockEntityContainerSlots;
import com.servermesh.common.blockentity.BlockEntityGuiState;

import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.item.ItemStack;

import java.util.Locale;

/**
 * Deterministic shift-click transaction path for Paper-backed block-entity
 * containers opened through the gateway.
 *
 * These windows are fake Minestom inventories whose contents are mirrored from
 * Paper. Letting Minestom run its own local shift-click transfer first can create
 * temporary duplicate stacks, stale previews, or source/destination mismatches
 * before Paper validates the write-back. ServerMesh therefore owns the shift
 * transaction for every Paper-backed container session: it proves the real player
 * source slot, applies a single local preview move, then the router sends that
 * resulting top-inventory state to Paper for authoritative validation.
 *
 * Special vanilla containers still keep explicit slot routing:
 * furnace-family inputs/fuel/output, brewing bottle/ingredient/fuel slots, and
 * crafter disabled slots/read-only preview handling. Plain rectangular containers
 * such as chests, barrels, shulker boxes, ender chests, hoppers, droppers, and
 * dispensers use their writable storage slot range.
 */
public final class ContainerShiftTransactionHandler {

    public record Result(boolean handled, boolean changed) {
        public static Result notHandled() {
            return new Result(false, false);
        }

        public static Result handled(boolean changed) {
            return new Result(true, changed);
        }
    }

    public Result tryHandle(InventoryPreClickEvent event, ContainerSession session) {
        if (event == null || session == null || event.getPlayer() == null || session.inventory == null) {
            return Result.notHandled();
        }
        if (!isShiftClick(event.getClick())) {
            return Result.notHandled();
        }

        int clickedSlot = event.getSlot();
        if (clickedSlot < 0) {
            return Result.notHandled();
        }

        boolean clickedTopInventory = event.getInventory() == session.inventory
                && clickedSlot >= 0
                && clickedSlot < session.inventorySize
                && ItemStackTransfer.sameItemStackShell(session.inventory.getItemStack(clickedSlot), event.getClickedItem());

        event.setCancelled(true);
        boolean changed;
        if (clickedTopInventory) {
            if (!isShiftSourceContainerSlot(session, clickedSlot)) {
                return Result.handled(false);
            }
            changed = shiftFromContainerToPlayer(event.getPlayer(), session, clickedSlot);
        } else {
            int playerSlot = resolvePlayerSourceSlot(event, session);
            changed = shiftFromPlayerToContainer(event.getPlayer(), session, playerSlot);
        }
        return Result.handled(changed);
    }

    public static boolean isShiftClick(Object click) {
        if (click == null) {
            return false;
        }
        String simpleName = click.getClass().getSimpleName();
        if (simpleName != null && simpleName.toLowerCase(Locale.ROOT).contains("shift")) {
            return true;
        }
        String value = click.toString();
        return value != null && value.toLowerCase(Locale.ROOT).contains("shift");
    }

    private int resolvePlayerSourceSlot(InventoryPreClickEvent event, ContainerSession session) {
        if (event == null || event.getPlayer() == null) {
            return -1;
        }
        ItemStack clicked = event.getClickedItem();
        int slot = event.getSlot();

        // Most reliable path in this project/version: when the clicked inventory is the
        // player's inventory, event.getSlot() is the Minestom PlayerInventory slot
        // (hotbar 0..8, main 9..35). Treat raw window conversion only as a fallback.
        if (GatewayInventorySlots.isUsablePlayerStorageSlot(slot)
                && ItemStackTransfer.sameItemStackShell(event.getPlayer().getInventory().getItemStack(slot), clicked)) {
            return slot;
        }

        int converted = GatewayInventorySlots.rawWindowSlotToPlayerInventorySlot(slot, session.inventorySize);
        if (GatewayInventorySlots.isUsablePlayerStorageSlot(converted)
                && ItemStackTransfer.sameItemStackShell(event.getPlayer().getInventory().getItemStack(converted), clicked)) {
            return converted;
        }

        int found = findExactPlayerStorageSlot(event.getPlayer(), clicked);
        return GatewayInventorySlots.isUsablePlayerStorageSlot(found) ? found : -1;
    }

    private int findExactPlayerStorageSlot(Player player, ItemStack clicked) {
        if (player == null || ItemStackTransfer.isEmptyItem(clicked)) {
            return -1;
        }
        for (int slot : GatewayInventorySlots.playerMainThenHotbarSlots()) {
            ItemStack candidate = player.getInventory().getItemStack(slot);
            if (ItemStackTransfer.sameItemStackShell(candidate, clicked) && candidate.amount() == clicked.amount()) {
                return slot;
            }
        }
        return -1;
    }

    private boolean shiftFromContainerToPlayer(Player player, ContainerSession session, int sourceSlot) {
        if (sourceSlot < 0 || sourceSlot >= session.inventory.getSize()) {
            return false;
        }
        ItemStack source = session.inventory.getItemStack(sourceSlot);
        if (ItemStackTransfer.isEmptyItem(source)) {
            return false;
        }
        ItemMoveResult result = ItemStackTransfer.insertIntoPlayerInventory(player, source, GatewayInventorySlots.playerMainThenHotbarSlots());
        if (!result.movedAny()) {
            return false;
        }
        ItemStackTransfer.setInventorySlot(session.inventory, sourceSlot, ItemStackTransfer.decrementItem(source, result.movedAmount()));
        return true;
    }

    private boolean shiftFromPlayerToContainer(Player player, ContainerSession session, int playerSlot) {
        if (!GatewayInventorySlots.isUsablePlayerStorageSlot(playerSlot)) {
            return false;
        }
        ItemStack source = player.getInventory().getItemStack(playerSlot);
        if (ItemStackTransfer.isEmptyItem(source)) {
            return false;
        }
        int[] destinations = shiftDestinations(session, source);
        if (destinations.length == 0) {
            return false;
        }
        ItemMoveResult result = ItemStackTransfer.insertIntoContainer(session.inventory, source, destinations);
        if (!result.movedAny()) {
            return false;
        }
        player.getInventory().setItemStack(playerSlot, ItemStackTransfer.decrementItem(source, result.movedAmount()));
        return true;
    }

    private int[] shiftDestinations(ContainerSession session, ItemStack source) {
        if (session == null || ItemStackTransfer.isEmptyItem(source)) {
            return new int[0];
        }
        String itemKey = ItemStackTransfer.materialKey(source);

        int[] destinations = crafterShiftDestinations(session);
        if (destinations.length > 0) {
            return destinations;
        }

        if (BrewingStandRules.isBrewingStand(session.blockType())) {
            // Brewing stands must never fall back to the generic rectangular-storage
            // path. Invalid items should be cancelled/refreshed, not inserted into the
            // first empty brewing slot and then rejected by Paper.
            return BrewingStandRules.shiftDestinations(itemKey);
        }

        destinations = SpecialGuiRules.shiftDestinations(session.blockType(), itemKey);
        if (destinations.length > 0) {
            return destinations;
        }
        return writableStorageDestinations(session);
    }

    private int[] crafterShiftDestinations(ContainerSession session) {
        if (session == null || !BlockEntityContainerSlots.isCrafter(session.blockType())) {
            return new int[0];
        }
        BlockEntityGuiState state = session.pendingGuiState != null
                ? session.pendingGuiState
                : (session.lastAuthoritativeSnapshot == null ? BlockEntityGuiState.EMPTY : session.lastAuthoritativeSnapshot.guiState());
        int[] slots = new int[BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE];
        int count = 0;
        for (int slot = 0; slot < BlockEntityContainerSlots.CRAFTER_STORAGE_SIZE; slot++) {
            if (!state.isCrafterSlotDisabled(slot)) {
                slots[count++] = slot;
            }
        }
        int[] destinations = new int[count];
        System.arraycopy(slots, 0, destinations, 0, count);
        return destinations;
    }

    private int[] writableStorageDestinations(ContainerSession session) {
        int limit = writableStorageLimit(session);
        if (limit <= 0) {
            return new int[0];
        }
        int[] slots = new int[limit];
        int count = 0;
        for (int slot = 0; slot < limit; slot++) {
            if (BlockEntityContainerSlots.isWritableStorageSlot(session.blockType(), slot, session.inventorySize)) {
                slots[count++] = slot;
            }
        }
        int[] destinations = new int[count];
        System.arraycopy(slots, 0, destinations, 0, count);
        return destinations;
    }

    private boolean isShiftSourceContainerSlot(ContainerSession session, int slot) {
        if (session == null || slot < 0 || slot >= session.inventory.getSize()) {
            return false;
        }
        if (BlockEntityContainerSlots.isClientReadOnlySlot(session.blockType(), slot)) {
            return false;
        }
        if (SpecialGuiRules.isFurnaceOutputSlot(session.blockType(), slot)) {
            return true;
        }
        return BlockEntityContainerSlots.isWritableStorageSlot(session.blockType(), slot, session.inventorySize);
    }

    private int writableStorageLimit(ContainerSession session) {
        if (session == null || session.inventory == null) {
            return 0;
        }
        int storageSize = BlockEntityContainerSlots.storageSize(session.blockType(), session.inventorySize);
        return Math.min(Math.max(0, storageSize), session.inventory.getSize());
    }
}
