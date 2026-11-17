package com.servermesh.gateway.inventory;

import com.servermesh.common.blockentity.BlockEntityItemSnapshot;
import com.servermesh.common.workstation.WorkstationRecipeOption;
import com.servermesh.common.workstation.WorkstationSnapshot;

import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.inventory.Inventory;
import net.minestom.server.inventory.InventoryProperty;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowPropertyPacket;
import net.minestom.server.recipe.Recipe;
import net.minestom.server.recipe.RecipeBookCategory;
import net.minestom.server.recipe.display.RecipeDisplay;
import net.minestom.server.recipe.display.SlotDisplay;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bridges Paper-authoritative stonecutter recipe options into the vanilla client UI.
 *
 * The result slot is only half of a stonecutter. The recipe option list is client-side protocol
 * state backed by recipe displays, and the client reports selected entries with a window-button
 * packet. This bridge owns that protocol layer so stonecutters do not get treated like ordinary
 * one-result workstations.
 */
public final class StonecutterRecipeBridge {
    private static final short NO_SELECTION = -1;

    private final GatewayPotionItemBridge potionItemBridge;
    private final Set<String> registeredRecipeKeys = ConcurrentHashMap.newKeySet();
    private final Map<Integer, String> recipeKeyByDisplayOrButtonId = new ConcurrentHashMap<>();

    public StonecutterRecipeBridge(GatewayPotionItemBridge potionItemBridge) {
        this.potionItemBridge = potionItemBridge;
    }

    public void apply(Player player, WorkstationSession session, WorkstationSnapshot snapshot) {
        if (player == null || session == null || snapshot == null || session.definition != WorkstationDefinition.STONECUTTER) {
            return;
        }
        List<WorkstationRecipeOption> options = snapshot.recipeOptions();
        String optionSignature = optionSignature(options);
        boolean optionSetChanged = !optionSignature.equals(session.stonecutterRecipeOptionSignature);
        session.recipeOptions = options;
        session.stonecutterRecipeOptionSignature = optionSignature;

        boolean addedRecipes = registerMissingRecipes(options);
        if (addedRecipes || optionSetChanged) {
            resendRecipeData(player);
            forceInputSlotReevaluation(player, session.inventory);
        }
        WorkstationRecipeOption localSelection = optionForRecipeKey(options, session.locallySelectedRecipeKey);
        String effectiveSelectedKey = snapshot.selectedRecipeKey();
        if (localSelection != null) {
            // A user-chosen stonecutter option is local menu state until the player takes the
            // output. Paper snapshots still tend to report the default/first recipe while
            // evaluating the same input, so do not let that default overwrite a still-valid local
            // selection.
            effectiveSelectedKey = localSelection.recipeKey();
            session.selectedRecipeKey = effectiveSelectedKey;
            setResultPreview(session.inventory, localSelection.resultItem());
        } else {
            session.locallySelectedRecipeKey = null;
            session.selectedRecipeKey = effectiveSelectedKey;
        }

        int selectedIndex = selectedIndex(options, effectiveSelectedKey);
        sendSelectedRecipe(player, session.inventory, selectedIndex);
        forceResultSlot(player, session.inventory);
    }

    /**
     * Applies a stonecutter recipe selection as local menu state.
     *
     * Selecting an option is not a Paper mutation. Paper already provided the authoritative
     * option list for the current input stack, and the real mutation happens later when the
     * player takes the result. Keeping selection local mirrors vanilla's StonecutterMenu: the
     * selected index changes the result preview, while take-result consumes input on the server.
     */
    public String selectOption(Player player, WorkstationSession session, int buttonId) {
        WorkstationRecipeOption option = optionForButton(session, buttonId);
        if (player == null || session == null || session.inventory == null || option == null) {
            if (session != null) {
                session.locallySelectedRecipeKey = null;
            }
            sendSelectedRecipe(player, session == null ? null : session.inventory, -1);
            return null;
        }
        String recipeKey = option.recipeKey();
        if (recipeKey == null || recipeKey.isBlank()) {
            session.locallySelectedRecipeKey = null;
            sendSelectedRecipe(player, session.inventory, -1);
            return null;
        }

        int selectedIndex = selectedIndex(session.recipeOptions, recipeKey);
        session.selectedRecipeKey = recipeKey;
        session.locallySelectedRecipeKey = recipeKey;
        setResultPreview(session.inventory, option.resultItem());
        sendSelectedRecipe(player, session.inventory, selectedIndex);
        forceResultSlot(player, session.inventory);
        return recipeKey;
    }

    /**
     * Re-sends the locally selected stonecutter result after the raw button packet has been
     * cancelled. Some Minestom snapshots still try to run their own local StonecutterMenu button
     * handler and can clear/replace the result preview after ServerMesh applies the Paper-derived
     * option. The gateway owns this transient menu state, so replay the selected property and result
     * slot once more on the following tick.
     */
    public String reapplySelection(Player player, WorkstationSession session) {
        if (player == null || session == null || session.inventory == null || session.definition != WorkstationDefinition.STONECUTTER) {
            return null;
        }
        WorkstationRecipeOption option = optionForRecipeKey(session.recipeOptions, session.locallySelectedRecipeKey);
        if (option == null || option.recipeKey() == null || option.recipeKey().isBlank()) {
            sendSelectedRecipe(player, session.inventory, -1);
            forceResultSlot(player, session.inventory);
            return null;
        }
        String recipeKey = option.recipeKey();
        int selectedIndex = selectedIndex(session.recipeOptions, recipeKey);
        session.selectedRecipeKey = recipeKey;
        setResultPreview(session.inventory, option.resultItem());
        sendSelectedRecipe(player, session.inventory, selectedIndex);
        forceResultSlot(player, session.inventory);
        return recipeKey;
    }

    public String recipeKeyForButton(WorkstationSession session, int buttonId) {
        WorkstationRecipeOption option = optionForButton(session, buttonId);
        return option == null ? null : option.recipeKey();
    }

    private WorkstationRecipeOption optionForButton(WorkstationSession session, int buttonId) {
        if (session == null || session.recipeOptions == null || buttonId < 0) {
            return null;
        }

        // Modern Minestom decodes the click-container-button values as VarInts. Do not truncate
        // button ids to an unsigned byte before this method: stonecutter recipe/display ids can
        // exceed 255 once the gateway has registered enough runtime Paper-discovered recipes.
        //
        // Vanilla usually sends the visible recipe index for the current filtered stonecutter menu.
        // Some protocol/client paths can surface the recipe-book display id instead. Prefer the
        // unambiguous visible index when it is in range, and use the display-id mapping for ids
        // outside the current visible option range.
        if (buttonId < session.recipeOptions.size()) {
            WorkstationRecipeOption option = session.recipeOptions.get(buttonId);
            if (option != null && option.recipeKey() != null && !option.recipeKey().isBlank()) {
                return option;
            }
        }

        return optionForMappedDisplayId(session, buttonId);
    }

    private WorkstationRecipeOption optionForMappedDisplayId(WorkstationSession session, int displayId) {
        if (session == null || session.recipeOptions == null || displayId < 0) {
            return null;
        }
        String mappedKey = recipeKeyByDisplayOrButtonId.get(displayId);
        if (mappedKey == null || mappedKey.isBlank()) {
            return null;
        }
        return optionForRecipeKey(session.recipeOptions, mappedKey);
    }


    private WorkstationRecipeOption optionForRecipeKey(List<WorkstationRecipeOption> options, String recipeKey) {
        if (options == null || options.isEmpty() || recipeKey == null || recipeKey.isBlank()) {
            return null;
        }
        for (WorkstationRecipeOption option : options) {
            if (option != null && recipeKey.equals(option.recipeKey())) {
                return option;
            }
        }
        return null;
    }

    public void sendSelectedRecipe(Player player, Inventory inventory, int selectedIndex) {
        if (player == null || inventory == null) {
            return;
        }
        short value = selectedIndex < 0 ? NO_SELECTION : (short) Math.min(selectedIndex, Short.MAX_VALUE);
        player.sendPacket(new WindowPropertyPacket(
                inventory.getWindowId(),
                InventoryProperty.STONECUTTER_SELECTED_RECIPE.getProperty(),
                value));
    }

    private boolean registerMissingRecipes(List<WorkstationRecipeOption> options) {
        if (options == null || options.isEmpty()) {
            return false;
        }
        boolean changed = false;
        for (WorkstationRecipeOption option : options) {
            if (option == null || option.recipeKey() == null || option.recipeKey().isBlank()) {
                continue;
            }
            String key = option.recipeKey().toLowerCase(Locale.ROOT);
            if (!registeredRecipeKeys.add(key)) {
                continue;
            }
            Material input = materialFromSnapshot(option.inputItem());
            ItemStack result = itemStackFromSnapshot(option.resultItem());
            if (input == null || input == Material.AIR || ItemStackTransfer.isEmptyItem(result)) {
                registeredRecipeKeys.remove(key);
                continue;
            }
            List<Integer> beforeDisplayIds = currentStonecutterDisplayIds();
            MinecraftServer.getRecipeManager().addRecipe(new MeshStonecutterRecipe(key, input, result));
            rememberNewDisplayIds(beforeDisplayIds, key);
            changed = true;
        }
        return changed;
    }

    private String optionSignature(List<WorkstationRecipeOption> options) {
        if (options == null || options.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (WorkstationRecipeOption option : options) {
            if (option == null) {
                continue;
            }
            builder.append(option.index()).append(':')
                    .append(option.recipeKey()).append(':')
                    .append(option.resultItem() == null ? "" : option.resultItem().item())
                    .append(':')
                    .append(option.resultItem() == null ? 0 : option.resultItem().amount())
                    .append('|');
        }
        return builder.toString();
    }

    private void forceInputSlotReevaluation(Player player, Inventory inventory) {
        if (player == null || inventory == null || inventory.getSize() <= 0) {
            return;
        }
        ItemStack input = inventory.getItemStack(0);
        // The vanilla client builds the stonecutter option list when the input slot changes. If
        // Paper discovers/registers recipes only after the first input click, the client already
        // evaluated the slot against an empty recipe table. Resending the same slot as a change
        // after the recipe declarations are resent forces a deterministic rebuild without changing
        // authoritative storage.
        player.sendPacket(new SetSlotPacket(inventory.getWindowId(), 0, (short) 0, ItemStack.AIR));
        player.sendPacket(new SetSlotPacket(inventory.getWindowId(), 0, (short) 0, input));
    }

    private void setResultPreview(Inventory inventory, BlockEntityItemSnapshot resultItem) {
        if (inventory == null || inventory.getSize() <= 1) {
            return;
        }
        inventory.setItemStack(1, itemStackFromSnapshot(resultItem));
        inventory.update();
    }

    private void forceResultSlot(Player player, Inventory inventory) {
        if (player == null || inventory == null || inventory.getSize() <= 1) {
            return;
        }
        player.sendPacket(new SetSlotPacket(inventory.getWindowId(), 0, (short) 1, inventory.getItemStack(1)));
    }

    private void resendRecipeData(Player player) {
        // Minestom caches the declare-recipes packet. Stonecutter options are discovered from
        // Paper at runtime, after the player has already joined, so the cached packet must be
        // invalidated before we resend it or the client keeps seeing an empty option grid.
        invalidateDeclareRecipesCache();
        try {
            player.sendPacket(MinecraftServer.getRecipeManager().getDeclareRecipesPacket());
        } catch (Throwable ignored) {
        }
        try {
            player.sendPacket(MinecraftServer.getRecipeManager().createRecipeBookResetPacket(player));
        } catch (Throwable ignored) {
        }
    }

    private List<Integer> currentStonecutterDisplayIds() {
        try {
            Object recipeManager = MinecraftServer.getRecipeManager();
            Field field = recipeManager.getClass().getDeclaredField("recipeBookEntryIdMap");
            field.setAccessible(true);
            Object value = field.get(recipeManager);
            if (value instanceof Map<?, ?> map) {
                Set<Integer> ids = ConcurrentHashMap.newKeySet();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    collectIntegerIds(entry.getKey(), ids);
                    collectIntegerIds(entry.getValue(), ids);
                }
                List<Integer> sorted = new ArrayList<>(ids);
                sorted.sort(Integer::compareTo);
                return sorted;
            }
        } catch (Throwable ignored) {
        }
        return List.of();
    }

    private void collectIntegerIds(Object value, Set<Integer> ids) {
        if (value == null || ids == null) {
            return;
        }
        if (value instanceof Number number) {
            ids.add(number.intValue());
            return;
        }
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                collectIntegerIds(entry.getKey(), ids);
                collectIntegerIds(entry.getValue(), ids);
            }
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            for (Object element : iterable) {
                collectIntegerIds(element, ids);
            }
        }
    }

    private void rememberNewDisplayIds(List<Integer> before, String recipeKey) {
        if (recipeKey == null || recipeKey.isBlank()) {
            return;
        }
        // Minestom builds/refreshes recipe-book entry ids lazily as part of the declare-recipes
        // packet. Force that cache to rebuild before comparing ids; otherwise the stonecutter
        // click packet may later contain a display id that we never mapped back to the Paper
        // recipe key.
        invalidateDeclareRecipesCache();
        try {
            MinecraftServer.getRecipeManager().getDeclareRecipesPacket();
        } catch (Throwable ignored) {
        }
        List<Integer> after = currentStonecutterDisplayIds();
        if (after.isEmpty()) {
            return;
        }
        Set<Integer> beforeSet = before == null ? Set.of() : Set.copyOf(before);
        for (Integer id : after) {
            if (id != null && !beforeSet.contains(id)) {
                recipeKeyByDisplayOrButtonId.put(id, recipeKey);
            }
        }
    }

    private void invalidateDeclareRecipesCache() {
        try {
            Object recipeManager = MinecraftServer.getRecipeManager();
            Field field = recipeManager.getClass().getDeclaredField("declareRecipesPacket");
            field.setAccessible(true);
            Object cachedPacket = field.get(recipeManager);
            if (cachedPacket != null) {
                cachedPacket.getClass().getMethod("invalidate").invoke(cachedPacket);
            }
        } catch (Throwable ignored) {
        }
    }

    private int selectedIndex(List<WorkstationRecipeOption> options, String selectedRecipeKey) {
        if (options == null || options.isEmpty() || selectedRecipeKey == null || selectedRecipeKey.isBlank()) {
            return options == null || options.isEmpty() ? -1 : 0;
        }
        for (int i = 0; i < options.size(); i++) {
            WorkstationRecipeOption option = options.get(i);
            if (option != null && selectedRecipeKey.equals(option.recipeKey())) {
                return i;
            }
        }
        return 0;
    }

    private Material materialFromSnapshot(BlockEntityItemSnapshot snapshot) {
        if (snapshot == null) {
            return null;
        }
        String key = normalizeKey(snapshot.item());
        if (key == null) {
            return null;
        }
        for (Material material : Material.values()) {
            if (material.key().asString().equals(key)) {
                return material;
            }
        }
        return null;
    }

    private ItemStack itemStackFromSnapshot(BlockEntityItemSnapshot snapshot) {
        if (snapshot == null) {
            return ItemStack.AIR;
        }
        Material material = materialFromSnapshot(snapshot);
        if (material == null || material == Material.AIR) {
            return ItemStack.AIR;
        }
        return potionItemBridge.itemStackForSnapshot(snapshot, material);
    }

    private String normalizeKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        return normalized.contains(":") ? normalized : "minecraft:" + normalized;
    }

    private record MeshStonecutterRecipe(String recipeKey, Material input, ItemStack result) implements Recipe {
        @Override
        public RecipeBookCategory recipeBookCategory() {
            return RecipeBookCategory.STONECUTTER;
        }

        @Override
        public List<RecipeDisplay> createRecipeDisplays() {
            return List.of(new RecipeDisplay.Stonecutter(
                    new SlotDisplay.Item(input),
                    new SlotDisplay.ItemStack(result),
                    new SlotDisplay.Item(Material.STONECUTTER)));
        }
    }
}
