package com.servermesh.gateway.inventory;

import com.servermesh.common.blockentity.BlockEntityItemSnapshot;
import com.servermesh.common.workstation.WorkstationSnapshot;

import net.minestom.server.inventory.Inventory;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Converts transient workstation windows to/from the shared wire model. */
public final class WorkstationSnapshotCodec {
    private final GatewayPotionItemBridge potionItemBridge;

    public WorkstationSnapshotCodec(GatewayPotionItemBridge potionItemBridge) {
        this.potionItemBridge = potionItemBridge;
    }

    public List<BlockEntityItemSnapshot> inputItems(WorkstationSession session) {
        if (session == null || session.inventory == null || session.definition == null) {
            return List.of();
        }
        List<BlockEntityItemSnapshot> items = new ArrayList<>();
        Set<Integer> consumedPreviousSlots = new HashSet<>();
        for (int slot : session.definition.inputSlots()) {
            if (slot < 0 || slot >= session.inventory.getSize()) {
                continue;
            }
            ItemStack stack = session.inventory.getItemStack(slot);
            if (ItemStackTransfer.isEmptyItem(stack)) {
                continue;
            }
            String key = ItemStackTransfer.materialKey(stack);
            int amount = stack.amount();
            BlockEntityItemSnapshot previous = matchingPreviousItem(session.lastSnapshot, slot, key, amount, consumedPreviousSlots);
            items.add(new BlockEntityItemSnapshot(
                    slot,
                    key,
                    amount,
                    previous == null ? null : previous.displayName(),
                    previous == null ? null : previous.itemStackData(),
                    potionItemBridge.structuredItemDataForGatewayStack(stack, previous, session.blockType, slot)));
        }
        return items;
    }

    public void applySnapshot(WorkstationSession session, WorkstationSnapshot snapshot) {
        applySnapshot(session, snapshot, true);
    }

    public void applySnapshot(WorkstationSession session, WorkstationSnapshot snapshot, boolean applyInputSlots) {
        if (session == null || session.inventory == null || session.definition == null || snapshot == null) {
            return;
        }
        if (applyInputSlots) {
            for (int inputSlot : session.definition.inputSlots()) {
                if (inputSlot >= 0 && inputSlot < session.inventory.getSize()) {
                    session.inventory.setItemStack(inputSlot, ItemStack.AIR);
                }
            }
        }
        for (int resultSlot : session.definition.resultSlots()) {
            if (resultSlot >= 0 && resultSlot < session.inventory.getSize()) {
                session.inventory.setItemStack(resultSlot, ItemStack.AIR);
            }
        }
        for (BlockEntityItemSnapshot item : snapshot.items()) {
            if (item == null || item.slot() < 0 || item.slot() >= session.inventory.getSize()) {
                continue;
            }
            boolean input = session.definition.isInputSlot(item.slot());
            boolean result = session.definition.isResultSlot(item.slot());
            if (!result && (!applyInputSlots || !input)) {
                continue;
            }
            Material material = materialFromKey(item.item());
            if (material == null || material == Material.AIR || item.amount() <= 0) {
                continue;
            }
            session.inventory.setItemStack(item.slot(), potionItemBridge.itemStackForSnapshot(item, material));
        }
        session.lastSnapshot = snapshot;
        session.lastRevision = snapshot.revision();
        session.selectedRecipeKey = snapshot.selectedRecipeKey();
        session.recipeOptions = snapshot.recipeOptions();
    }

    public ItemStack itemStackFor(BlockEntityItemSnapshot item) {
        if (item == null || item.amount() <= 0) {
            return ItemStack.AIR;
        }
        Material material = materialFromKey(item.item());
        if (material == null || material == Material.AIR) {
            return ItemStack.AIR;
        }
        return potionItemBridge.itemStackForSnapshot(item, material);
    }

    private BlockEntityItemSnapshot matchingPreviousItem(WorkstationSnapshot previousSnapshot,
                                                         int preferredSlot,
                                                         String itemKey,
                                                         int amount,
                                                         Set<Integer> consumedPreviousSlots) {
        if (previousSnapshot == null || previousSnapshot.items() == null) {
            return null;
        }
        for (BlockEntityItemSnapshot previous : previousSnapshot.items()) {
            if (previous == null || previous.slot() != preferredSlot || consumedPreviousSlots.contains(previous.slot())) {
                continue;
            }
            if (sameItemShell(previous, itemKey, amount) && hasMetadata(previous)) {
                consumedPreviousSlots.add(previous.slot());
                return previous;
            }
        }
        for (BlockEntityItemSnapshot previous : previousSnapshot.items()) {
            if (previous == null || consumedPreviousSlots.contains(previous.slot())) {
                continue;
            }
            if (sameItemShell(previous, itemKey, amount) && hasMetadata(previous)) {
                consumedPreviousSlots.add(previous.slot());
                return previous;
            }
        }
        return null;
    }

    private boolean sameItemShell(BlockEntityItemSnapshot previous, String itemKey, int amount) {
        if (previous == null || previous.amount() != amount) {
            return false;
        }
        String previousKey = normalizeMaterialKey(previous.item());
        String currentKey = normalizeMaterialKey(itemKey);
        return previousKey != null && previousKey.equals(currentKey);
    }

    private boolean hasMetadata(BlockEntityItemSnapshot previous) {
        return previous != null && (previous.itemStackData() != null || previous.itemData() != null || previous.displayName() != null);
    }

    private Material materialFromKey(String key) {
        String normalized = normalizeMaterialKey(key);
        if (normalized == null) {
            return null;
        }
        for (Material material : Material.values()) {
            if (material.key().asString().equals(normalized)) {
                return material;
            }
        }
        return null;
    }

    private String normalizeMaterialKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.contains(":") ? key.toLowerCase(Locale.ROOT) : "minecraft:" + key.toLowerCase(Locale.ROOT);
        return normalized;
    }
}
