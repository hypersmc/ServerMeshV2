package com.servermesh.gateway.inventory;

import com.servermesh.common.blockentity.BlockEntityGuiState;
import com.servermesh.common.blockentity.BlockEntitySnapshot;

import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryProperty;

/**
 * Applies Paper-authoritative animated GUI properties to an already-open
 * Minestom inventory window.
 *
 * This is deliberately separate from slot transactions. Slots are content;
 * properties are display state (flame, cook arrow, brew progress, fuel). Keeping
 * them separate prevents stale progress snapshots from being treated as item
 * edits and stops item transactions from accidentally resetting animations.
 */
public final class ContainerGuiAnimationApplier {
    public void apply(Inventory inventory, BlockEntitySnapshot snapshot) {
        if (!(inventory instanceof AnimatedContainerInventory animated) || snapshot == null) {
            return;
        }
        apply(animated, snapshot.guiState());
    }

    public void apply(AnimatedContainerInventory inventory, BlockEntityGuiState state) {
        if (inventory == null || state == null || !state.hasAnimatedProperties()) {
            return;
        }
        if (state.isFurnaceLike()) {
            inventory.sendGuiProperty(InventoryProperty.FURNACE_FIRE_ICON, state.furnaceBurnTime());
            inventory.sendGuiProperty(InventoryProperty.FURNACE_MAXIMUM_FUEL_BURN_TIME, state.furnaceMaxBurnTime());
            inventory.sendGuiProperty(InventoryProperty.FURNACE_PROGRESS_ARROW, state.furnaceCookTime());
            inventory.sendGuiProperty(InventoryProperty.FURNACE_MAXIMUM_PROGRESS, state.furnaceCookTimeTotal());
            return;
        }
        if (state.isBrewingStand()) {
            inventory.sendGuiProperty(InventoryProperty.BREWING_STAND_BREW_TIME, state.brewingTime());
            inventory.sendGuiProperty(InventoryProperty.BREWING_STAND_FUEL_TIME, state.brewingFuel());
        }
    }

    public String fingerprint(BlockEntitySnapshot snapshot) {
        if (snapshot == null || snapshot.guiState() == null) {
            return BlockEntityGuiState.EMPTY.fingerprint();
        }
        return snapshot.guiState().fingerprint();
    }

    public boolean hasAnimatedProperties(BlockEntitySnapshot snapshot) {
        return snapshot != null && snapshot.guiState() != null && snapshot.guiState().hasAnimatedProperties();
    }
}
