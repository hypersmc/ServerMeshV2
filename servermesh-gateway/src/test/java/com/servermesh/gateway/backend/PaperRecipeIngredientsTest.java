package com.servermesh.gateway.backend;

import java.util.Map;
import net.kyori.adventure.key.Key;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.HolderSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PaperRecipeIngredientsTest {
    private static final Key TAG = Key.key("minecraft:planks");

    @Test void resolvesOnlyThisSessionsItemTagAndCopiesArrays() {
        int[] ids = {4, 8};
        var tags = PaperRecipeIngredients.snapshot(Map.of(
                Key.key("minecraft:item"), Map.of(TAG, ids),
                Key.key("minecraft:block"), Map.of(TAG, new int[]{99})));
        ids[0] = 100;
        var expanded = PaperRecipeIngredients.expand(new HolderSet(TAG), tags);
        assertNull(expanded.getLocation());
        assertArrayEquals(new int[]{4, 8}, expanded.getHolders());
        expanded.getHolders()[0] = 999;
        assertArrayEquals(new int[]{4, 8},
                PaperRecipeIngredients.expand(new HolderSet(TAG), tags).getHolders());
    }

    @Test void explicitItemsArePreservedAndUnknownTagFailsClosed() {
        assertArrayEquals(new int[]{2, 5},
                PaperRecipeIngredients.expand(new HolderSet(new int[]{2, 5}), Map.of()).getHolders());
        assertThrows(IllegalArgumentException.class,
                () -> PaperRecipeIngredients.expand(new HolderSet(TAG), Map.of()));
    }
}
