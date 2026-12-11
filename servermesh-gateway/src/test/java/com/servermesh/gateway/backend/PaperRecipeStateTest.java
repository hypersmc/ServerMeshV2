package com.servermesh.gateway.backend;

import net.minestom.server.network.packet.server.play.DeclareRecipesPacket;
import net.minestom.server.network.packet.server.play.RecipeBookAddPacket;
import net.minestom.server.network.packet.server.play.RecipeBookRemovePacket;
import net.minestom.server.recipe.RecipeBookCategory;
import net.minestom.server.recipe.display.RecipeDisplay;
import net.minestom.server.recipe.display.SlotDisplay;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class PaperRecipeStateTest {
    private static RecipeBookAddPacket.Entry entry(int id) {
        var empty = SlotDisplay.Empty.INSTANCE;
        return new RecipeBookAddPacket.Entry(id,
                new RecipeDisplay.CraftingShapeless(List.of(empty), empty, empty),
                null, RecipeBookCategory.CRAFTING_MISC, null, (byte) 0);
    }
    private static DeclareRecipesPacket catalogue() {
        return new DeclareRecipesPacket(Map.of(), List.of());
    }

    @Test void onlyPublishedRecipesOfThisSessionMayBeRequested() {
        var west = new PaperRecipeState();
        var east = new PaperRecipeState();
        west.accept(catalogue());
        west.accept(new RecipeBookAddPacket(List.of(entry(7)), true));
        east.accept(catalogue());
        east.accept(new RecipeBookAddPacket(List.of(entry(9)), true));
        assertFalse(west.knowsRecipe(7));
        west.published = true;
        east.published = true;
        assertTrue(west.knowsRecipe(7));
        assertFalse(east.knowsRecipe(7));
        assertTrue(east.knowsRecipe(9));
    }

    @Test void replaceAndRemoveProduceCompleteResetSnapshot() {
        var state = new PaperRecipeState();
        state.accept(catalogue());
        state.accept(new RecipeBookAddPacket(List.of(entry(1)), true));
        state.accept(new RecipeBookAddPacket(List.of(entry(2)), false));
        state.accept(new RecipeBookRemovePacket(List.of(1)));
        var book = (RecipeBookAddPacket) state.snapshot().getLast();
        assertTrue(book.replace());
        assertEquals(List.of(2), book.entries().stream().map(RecipeBookAddPacket.Entry::displayId).toList());
        state.accept(new RecipeBookAddPacket(List.of(entry(3)), true));
        book = (RecipeBookAddPacket) state.snapshot().getLast();
        assertEquals(List.of(3), book.entries().stream().map(RecipeBookAddPacket.Entry::displayId).toList());
    }

    @Test void decodeFailureClearsBookAndBlocksRecipeRequests() {
        var state = new PaperRecipeState();
        state.accept(catalogue());
        state.accept(new RecipeBookAddPacket(List.of(entry(7)), true));
        state.published = true;
        state.invalidateCatalogue();
        assertFalse(state.knowsRecipe(7));
        assertTrue(((RecipeBookAddPacket) state.snapshot().getLast()).entries().isEmpty());
        state.accept(catalogue());
        state.invalidateBook();
        state.accept(new RecipeBookAddPacket(List.of(entry(8)), false));
        assertFalse(state.knowsRecipe(8));
        assertTrue(((RecipeBookAddPacket) state.snapshot().getLast()).entries().isEmpty());
    }
}
