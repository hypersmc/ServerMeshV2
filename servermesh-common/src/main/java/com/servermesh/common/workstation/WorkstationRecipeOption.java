package com.servermesh.common.workstation;

import com.servermesh.common.blockentity.BlockEntityItemSnapshot;

/**
 * One Paper-authoritative recipe option for transient workstation UIs.
 *
 * Stonecutters are the first workstation that need this: the client-side list is not a normal
 * storage slot, while the gateway still needs a stable Paper recipe key for selection/take-result
 * transactions. The input/display/result items are snapshots so the gateway can render/register
 * the option without guessing from its local item table.
 */
public record WorkstationRecipeOption(
        int index,
        String recipeKey,
        BlockEntityItemSnapshot inputItem,
        BlockEntityItemSnapshot resultItem
) {
    public WorkstationRecipeOption {
        index = Math.max(0, index);
        recipeKey = recipeKey == null || recipeKey.isBlank() ? null : recipeKey;
    }
}
