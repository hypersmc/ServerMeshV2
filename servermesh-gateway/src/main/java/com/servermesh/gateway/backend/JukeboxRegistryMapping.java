package com.servermesh.gateway.backend;

import net.kyori.adventure.key.Key;
import java.util.List;
import java.util.function.ToIntFunction;

/** Jukebox song IDs are local to a connection's dynamic registry. */
final class JukeboxRegistryMapping {
    private JukeboxRegistryMapping() {}

    static int translate(List<Key> backendKeys, int backendId, ToIntFunction<Key> frontendLookup) {
        if (backendId < 0 || backendId >= backendKeys.size()) return -1;
        return frontendLookup.applyAsInt(backendKeys.get(backendId));
    }
}
