package com.servermesh.gateway.inventory;

import net.minestom.server.entity.Player;
import net.minestom.server.event.inventory.InventoryPreClickEvent;
import net.minestom.server.item.ItemStack;

import java.util.Locale;
import java.util.Set;

/**
 * Deterministic shift-click path for transient Paper-authoritative workstation
 * windows. These inventories are not real Minestom containers; allowing local
 * special-menu shift handling to mutate the player inventory before Paper sees
 * the resulting input state can create fake duplicates, stale preview stacks, or
 * lost items when a Paper refresh races the click. ServerMesh therefore owns the
 * shift transaction for workstation families whose slot movement can be safely
 * expressed locally, then asks Paper to evaluate the new workstation input state.
 */
public final class WorkstationShiftTransactionHandler {
    private static final Set<String> BEACON_PAYMENT_ITEMS = Set.of(
            "minecraft:emerald",
            "minecraft:diamond",
            "minecraft:gold_ingot",
            "minecraft:iron_ingot",
            "minecraft:netherite_ingot");

    public record Result(boolean handled, boolean changed) {
        public static Result notHandled() {
            return new Result(false, false);
        }

        public static Result handled(boolean changed) {
            return new Result(true, changed);
        }
    }

    public Result tryHandle(InventoryPreClickEvent event, WorkstationSession session) {
        if (event == null || session == null || event.getPlayer() == null || session.inventory == null || session.definition == null) {
            return Result.notHandled();
        }
        if (!ContainerShiftTransactionHandler.isShiftClick(event.getClick())) {
            return Result.notHandled();
        }
        if (!supportsDeterministicShift(session.definition)) {
            return Result.notHandled();
        }

        int clickedSlot = event.getSlot();
        if (clickedSlot < 0) {
            return Result.notHandled();
        }

        boolean clickedTopInventory = event.getInventory() == session.inventory
                && clickedSlot >= 0
                && clickedSlot < session.inventory.getSize();

        // Let the router's existing beacon validation path produce the user-facing
        // rejection/action-bar for invalid payment items. Valid beacon payments are
        // handled here so Minestom does not locally race the gateway-owned slot.
        if (!clickedTopInventory && session.definition == WorkstationDefinition.BEACON) {
            int playerSlot = resolvePlayerSourceSlot(event, session);
            ItemStack source = GatewayInventorySlots.isUsablePlayerStorageSlot(playerSlot)
                    ? event.getPlayer().getInventory().getItemStack(playerSlot)
                    : ItemStack.AIR;
            if (!isBeaconPaymentItem(ItemStackTransfer.materialKey(source))) {
                return Result.notHandled();
            }
        }

        event.setCancelled(true);
        boolean changed;
        if (clickedTopInventory) {
            if (!session.definition.isInputSlot(clickedSlot)) {
                return Result.handled(false);
            }
            changed = shiftFromWorkstationInputToPlayer(event.getPlayer(), session, clickedSlot);
        } else {
            int playerSlot = resolvePlayerSourceSlot(event, session);
            changed = shiftFromPlayerToWorkstationInputs(event.getPlayer(), session, playerSlot);
        }
        return Result.handled(changed);
    }

    private boolean supportsDeterministicShift(WorkstationDefinition definition) {
        return switch (definition) {
            case CRAFTING_TABLE,
                 STONECUTTER,
                 SMITHING_TABLE,
                 ANVIL,
                 CHIPPED_ANVIL,
                 DAMAGED_ANVIL,
                 BEACON,
                 CARTOGRAPHY_TABLE,
                 GRINDSTONE,
                 ENCHANTING_TABLE,
                 LOOM -> true;
        };
    }

    private int resolvePlayerSourceSlot(InventoryPreClickEvent event, WorkstationSession session) {
        ItemStack clicked = event.getClickedItem();
        int slot = event.getSlot();

        if (GatewayInventorySlots.isUsablePlayerStorageSlot(slot)
                && ItemStackTransfer.sameItemStackShell(event.getPlayer().getInventory().getItemStack(slot), clicked)) {
            return slot;
        }

        int converted = GatewayInventorySlots.rawWindowSlotToPlayerInventorySlot(slot, session.inventory.getSize());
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

    private boolean shiftFromPlayerToWorkstationInputs(Player player, WorkstationSession session, int playerSlot) {
        if (!GatewayInventorySlots.isUsablePlayerStorageSlot(playerSlot)) {
            return false;
        }
        ItemStack source = player.getInventory().getItemStack(playerSlot);
        if (ItemStackTransfer.isEmptyItem(source)) {
            return false;
        }
        int[] destinations = inputDestinationsFor(session, source);
        if (destinations.length == 0) {
            return false;
        }
        ItemMoveResult result = ItemStackTransfer.insertIntoContainer(session.inventory, source, destinations);
        if (!result.movedAny()) {
            return false;
        }
        player.getInventory().setItemStack(playerSlot, ItemStackTransfer.decrementItem(source, result.movedAmount()));
        clearAuthoritativePreviewSlots(session);
        return true;
    }

    private int[] inputDestinationsFor(WorkstationSession session, ItemStack source) {
        if (session == null || session.definition == null || ItemStackTransfer.isEmptyItem(source)) {
            return new int[0];
        }
        String materialKey = ItemStackTransfer.materialKey(source);
        return switch (session.definition) {
            case CRAFTING_TABLE -> session.definition.inputSlots();
            case STONECUTTER -> new int[]{0};
            case BEACON -> isBeaconPaymentItem(materialKey) ? new int[]{0} : new int[0];
            case SMITHING_TABLE -> smithingDestinations(materialKey, session);
            case ANVIL, CHIPPED_ANVIL, DAMAGED_ANVIL -> anvilDestinations(session);
            case CARTOGRAPHY_TABLE -> cartographyDestinations(materialKey, session);
            case GRINDSTONE -> firstEmptyInputDestinations(session, 0, 1);
            case ENCHANTING_TABLE -> enchantingDestinations(materialKey, session);
            case LOOM -> loomDestinations(materialKey, session);
        };
    }

    private int[] smithingDestinations(String materialKey, WorkstationSession session) {
        if (isSmithingTemplate(materialKey)) {
            return new int[]{0};
        }
        // Prefer filling the active recipe shape when one is already established. This keeps
        // armor/tools in the base slot and upgrade/trim materials in the addition slot better
        // than the old local menu race, while still allowing Paper to authoritatively reject
        // invalid combinations during preview/take-result.
        if (!isEmptySlot(session, 1)) {
            return new int[]{2};
        }
        if (!isEmptySlot(session, 2)) {
            return new int[]{1};
        }
        return new int[]{1, 2};
    }

    private int[] anvilDestinations(WorkstationSession session) {
        if (!isEmptySlot(session, 0)) {
            return new int[]{1};
        }
        if (!isEmptySlot(session, 1)) {
            return new int[]{0};
        }
        return new int[]{0, 1};
    }

    private int[] cartographyDestinations(String materialKey, WorkstationSession session) {
        if (isFilledMap(materialKey)) {
            return isEmptySlot(session, 0) ? new int[]{0} : new int[0];
        }
        if (isCartographyAddition(materialKey)) {
            return isEmptySlot(session, 1) ? new int[]{1} : new int[0];
        }
        return new int[0];
    }

    private int[] enchantingDestinations(String materialKey, WorkstationSession session) {
        if (isLapis(materialKey)) {
            return isEmptySlot(session, 1) ? new int[]{1} : new int[0];
        }
        return isEmptySlot(session, 0) ? new int[]{0} : new int[0];
    }

    private int[] loomDestinations(String materialKey, WorkstationSession session) {
        if (isBannerItem(materialKey)) {
            return isEmptySlot(session, 0) ? new int[]{0} : new int[0];
        }
        if (isDyeItem(materialKey)) {
            return isEmptySlot(session, 1) ? new int[]{1} : new int[0];
        }
        if (isBannerPatternItem(materialKey)) {
            return isEmptySlot(session, 2) ? new int[]{2} : new int[0];
        }
        return new int[0];
    }

    private int[] firstEmptyInputDestinations(WorkstationSession session, int... slots) {
        if (session == null || slots == null || slots.length == 0) {
            return new int[0];
        }
        int count = 0;
        for (int slot : slots) {
            if (isEmptySlot(session, slot)) {
                count++;
            }
        }
        if (count == 0) {
            return new int[0];
        }
        int[] result = new int[count];
        int index = 0;
        for (int slot : slots) {
            if (isEmptySlot(session, slot)) {
                result[index++] = slot;
            }
        }
        return result;
    }

    private boolean shiftFromWorkstationInputToPlayer(Player player, WorkstationSession session, int inputSlot) {
        if (inputSlot < 0 || inputSlot >= session.inventory.getSize()) {
            return false;
        }
        ItemStack source = session.inventory.getItemStack(inputSlot);
        if (ItemStackTransfer.isEmptyItem(source)) {
            return false;
        }
        ItemMoveResult result = ItemStackTransfer.insertIntoPlayerInventory(player, source, GatewayInventorySlots.playerMainThenHotbarSlots());
        if (!result.movedAny()) {
            return false;
        }
        ItemStackTransfer.setInventorySlot(session.inventory, inputSlot, ItemStackTransfer.decrementItem(source, result.movedAmount()));
        clearAuthoritativePreviewSlots(session);
        return true;
    }

    private boolean isEmptySlot(WorkstationSession session, int slot) {
        return session == null || session.inventory == null || slot < 0 || slot >= session.inventory.getSize()
                || ItemStackTransfer.isEmptyItem(session.inventory.getItemStack(slot));
    }

    private boolean isBeaconPaymentItem(String materialKey) {
        return materialKey != null && BEACON_PAYMENT_ITEMS.contains(materialKey.toLowerCase(Locale.ROOT));
    }

    private boolean isSmithingTemplate(String materialKey) {
        return materialKey != null && materialKey.toLowerCase(Locale.ROOT).endsWith("_smithing_template");
    }

    private boolean isFilledMap(String materialKey) {
        return "minecraft:filled_map".equals(normalizedMaterialKey(materialKey));
    }

    private boolean isCartographyAddition(String materialKey) {
        String key = normalizedMaterialKey(materialKey);
        return "minecraft:map".equals(key)
                || "minecraft:paper".equals(key)
                || "minecraft:glass_pane".equals(key);
    }

    private boolean isLapis(String materialKey) {
        return "minecraft:lapis_lazuli".equals(normalizedMaterialKey(materialKey));
    }

    private boolean isBannerItem(String materialKey) {
        String key = normalizedMaterialKey(materialKey);
        return key != null && key.endsWith("_banner") && !key.endsWith("_wall_banner");
    }

    private boolean isDyeItem(String materialKey) {
        String key = normalizedMaterialKey(materialKey);
        return key != null && key.endsWith("_dye");
    }

    private boolean isBannerPatternItem(String materialKey) {
        String key = normalizedMaterialKey(materialKey);
        return key != null && key.endsWith("_banner_pattern");
    }

    private String normalizedMaterialKey(String materialKey) {
        return materialKey == null ? null : materialKey.toLowerCase(Locale.ROOT);
    }

    private void clearAuthoritativePreviewSlots(WorkstationSession session) {
        if (session == null || session.inventory == null || session.definition == null) {
            return;
        }
        for (int slot : session.definition.resultSlots()) {
            if (slot >= 0 && slot < session.inventory.getSize()) {
                session.inventory.setItemStack(slot, ItemStack.AIR);
            }
        }
        if (session.definition == WorkstationDefinition.STONECUTTER) {
            session.selectedRecipeKey = null;
            session.locallySelectedRecipeKey = null;
        }
    }
}
