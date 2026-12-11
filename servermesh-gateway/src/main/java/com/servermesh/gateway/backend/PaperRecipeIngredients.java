package com.servermesh.gateway.backend;

import java.util.HashMap;
import java.util.Map;
import net.kyori.adventure.key.Key;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.HolderSet;

/** Per-session Paper item tag expansion; no fabricated or cross-shard ingredients. */
final class PaperRecipeIngredients {
    private PaperRecipeIngredients() {}

    static Map<Key, int[]> snapshot(Map<Key, Map<Key, int[]>> registries) {
        Map<Key, int[]> items = registries.get(Key.key("minecraft:item"));
        if (items == null) return Map.of();
        Map<Key, int[]> copy = new HashMap<>();
        items.forEach((key, ids) -> copy.put(key, ids.clone()));
        return Map.copyOf(copy);
    }

    static HolderSet expand(HolderSet ingredient, Map<Key, int[]> itemTags) {
        int[] ids = ingredient.resolve(itemTags::get);
        if (ids == null || ids.length == 0) {
            throw new IllegalArgumentException("missing or empty Paper recipe item tag: " + ingredient.getLocation());
        }
        return new HolderSet(ids.clone());
    }
}
