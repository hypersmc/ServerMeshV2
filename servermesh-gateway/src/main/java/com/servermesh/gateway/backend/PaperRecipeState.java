package com.servermesh.gateway.backend;

import net.minestom.server.network.packet.server.ServerPacket;
import net.minestom.server.network.packet.server.play.DeclareRecipesPacket;
import net.minestom.server.network.packet.server.play.RecipeBookAddPacket;
import net.minestom.server.network.packet.server.play.RecipeBookRemovePacket;
import net.minestom.server.network.packet.server.play.RecipeBookSettingsPacket;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Per-backend recipe IDs never share a cache with another shard. Caller holds this lock. */
final class PaperRecipeState {
    private DeclareRecipesPacket catalogue;
    private RecipeBookSettingsPacket settings;
    private final Map<Integer, RecipeBookAddPacket.Entry> unlocked = new LinkedHashMap<>();
    private boolean bookComplete;
    boolean published;

    void accept(ServerPacket.Play packet) {
        if (packet instanceof DeclareRecipesPacket p) catalogue = p;
        else if (packet instanceof RecipeBookSettingsPacket p) settings = p;
        else if (packet instanceof RecipeBookAddPacket p) {
            if (p.replace()) {
                unlocked.clear();
                bookComplete = true;
            }
            if (bookComplete) for (var entry : p.entries()) unlocked.put(entry.displayId(), entry);
        } else if (packet instanceof RecipeBookRemovePacket p) {
            for (int id : p.displayIds()) unlocked.remove(id);
        }
    }

    void invalidateCatalogue() { catalogue = null; }
    void invalidateBook() { unlocked.clear(); bookComplete = false; }

    boolean catalogueReady() { return published && catalogue != null; }
    boolean bookReady() { return catalogueReady() && bookComplete; }
    boolean knowsRecipe(int id) { return bookReady() && unlocked.containsKey(id); }

    List<ServerPacket.Play> snapshot() {
        var packets = new ArrayList<ServerPacket.Play>();
        packets.add(catalogue == null ? new DeclareRecipesPacket(Map.of(), List.of()) : catalogue);
        if (settings != null) packets.add(settings);
        packets.add(new RecipeBookAddPacket(catalogue != null && bookComplete ? List.copyOf(unlocked.values()) : List.of(), true));
        return List.copyOf(packets);
    }
}
