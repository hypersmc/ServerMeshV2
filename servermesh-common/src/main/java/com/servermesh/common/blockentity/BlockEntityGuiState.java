package com.servermesh.common.blockentity;

import java.util.Locale;

/**
 * Client-visible block-entity GUI state.
 *
 * Items and GUI state intentionally travel together in BlockEntitySnapshot so the gateway can
 * render a Paper-authored window without inventing local behavior. Animated values are display
 * state (furnace flame/cook arrow, brewing progress/fuel). Crafter slot state is also GUI state:
 * vanilla crafters expose nine container-data entries for disabled/enabled matrix slots plus a
 * powered entry. The disabled mask is gameplay state and participates in the container state hash;
 * the powered flag is display/state feedback only and is not written by the gateway.
 */
public record BlockEntityGuiState(
        String kind,
        int furnaceBurnTime,
        int furnaceMaxBurnTime,
        int furnaceCookTime,
        int furnaceCookTimeTotal,
        int brewingTime,
        int brewingFuel,
        int brewingRecipeTime,
        int crafterDisabledSlotsMask,
        boolean crafterTriggered
) {
    public static final int CRAFTER_SLOT_COUNT = 9;
    public static final int CRAFTER_DISABLED_MASK_LIMIT = (1 << CRAFTER_SLOT_COUNT) - 1;

    public static final BlockEntityGuiState EMPTY = new BlockEntityGuiState(
            "none", 0, 0, 0, 0, 0, 0, 0, 0, false);

    public BlockEntityGuiState {
        kind = kind == null || kind.isBlank() ? "none" : kind.toLowerCase(Locale.ROOT);
        furnaceBurnTime = clampShort(furnaceBurnTime);
        furnaceMaxBurnTime = clampShort(furnaceMaxBurnTime);
        furnaceCookTime = clampShort(furnaceCookTime);
        furnaceCookTimeTotal = clampShort(furnaceCookTimeTotal);
        brewingTime = clampShort(brewingTime);
        brewingFuel = clampShort(brewingFuel);
        brewingRecipeTime = clampShort(brewingRecipeTime);
        crafterDisabledSlotsMask = crafterDisabledSlotsMask & CRAFTER_DISABLED_MASK_LIMIT;
    }

    /**
     * Backward-compatible constructor for older call sites that only know furnace/brewing fields.
     */
    public BlockEntityGuiState(
            String kind,
            int furnaceBurnTime,
            int furnaceMaxBurnTime,
            int furnaceCookTime,
            int furnaceCookTimeTotal,
            int brewingTime,
            int brewingFuel,
            int brewingRecipeTime
    ) {
        this(kind, furnaceBurnTime, furnaceMaxBurnTime, furnaceCookTime, furnaceCookTimeTotal,
                brewingTime, brewingFuel, brewingRecipeTime, 0, false);
    }

    public static BlockEntityGuiState furnace(int burnTime, int maxBurnTime, int cookTime, int cookTimeTotal) {
        return new BlockEntityGuiState("furnace", burnTime, maxBurnTime, cookTime, cookTimeTotal, 0, 0, 0, 0, false);
    }

    public static BlockEntityGuiState brewingStand(int brewingTime, int fuelLevel, int recipeBrewTime) {
        return new BlockEntityGuiState("brewing_stand", 0, 0, 0, 0, brewingTime, fuelLevel, recipeBrewTime, 0, false);
    }

    public static BlockEntityGuiState crafter(int disabledSlotsMask, boolean triggered) {
        return new BlockEntityGuiState("crafter", 0, 0, 0, 0, 0, 0, 0, disabledSlotsMask, triggered);
    }

    public BlockEntityGuiState withCrafterDisabledSlot(int slot, boolean disabled) {
        if (slot < 0 || slot >= CRAFTER_SLOT_COUNT) {
            return this;
        }
        int bit = 1 << slot;
        int nextMask = disabled ? (crafterDisabledSlotsMask | bit) : (crafterDisabledSlotsMask & ~bit);
        return crafter(nextMask, crafterTriggered);
    }

    public BlockEntityGuiState toggleCrafterDisabledSlot(int slot) {
        if (slot < 0 || slot >= CRAFTER_SLOT_COUNT) {
            return this;
        }
        return withCrafterDisabledSlot(slot, !isCrafterSlotDisabled(slot));
    }

    public boolean hasAnimatedProperties() {
        return isFurnaceLike() || isBrewingStand();
    }

    public boolean hasCrafterSlotState() {
        return isCrafter();
    }

    public boolean isFurnaceLike() {
        return "furnace".equals(kind)
                || "blast_furnace".equals(kind)
                || "smoker".equals(kind);
    }

    public boolean isBrewingStand() {
        return "brewing_stand".equals(kind);
    }

    public boolean isCrafter() {
        return "crafter".equals(kind);
    }

    public boolean isCrafterSlotDisabled(int slot) {
        return slot >= 0 && slot < CRAFTER_SLOT_COUNT && (crafterDisabledSlotsMask & (1 << slot)) != 0;
    }

    public String fingerprint() {
        return kind + ':'
                + furnaceBurnTime + ':'
                + furnaceMaxBurnTime + ':'
                + furnaceCookTime + ':'
                + furnaceCookTimeTotal + ':'
                + brewingTime + ':'
                + brewingFuel + ':'
                + brewingRecipeTime + ':'
                + crafterDisabledSlotsMask + ':'
                + (crafterTriggered ? 1 : 0);
    }

    /**
     * Portion of GUI state that belongs in the authoritative container state hash.
     *
     * Redstone powered/triggered state is intentionally excluded: it can change due to world
     * simulation while a player is editing the inventory and should not make an unrelated item edit
     * stale. The disabled matrix mask is player-editable container state and must be protected from
     * stale overwrites just like item contents.
     */
    public String containerStateFingerprint(String blockType) {
        String key = blockType == null ? "" : blockType.toLowerCase(Locale.ROOT);
        if ("minecraft:crafter".equals(key) || isCrafter()) {
            return "crafter-disabled=" + crafterDisabledSlotsMask;
        }
        return "none";
    }

    private static int clampShort(int value) {
        if (value < 0) {
            return 0;
        }
        return Math.min(value, Short.MAX_VALUE);
    }
}
