package com.servermesh.gateway.backend;

import net.kyori.adventure.key.Key;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.assertEquals;

class JukeboxRegistryMappingTest {
    @Test void remapsSongByKeyNotNumericId() {
        var cat = Key.key("minecraft:cat");
        var blocks = Key.key("minecraft:blocks");
        var frontend = Map.of(cat, 8, blocks, 2);
        assertEquals(8, JukeboxRegistryMapping.translate(List.of(cat, blocks), 0,
                key -> frontend.getOrDefault(key, -1)));
        assertEquals(2, JukeboxRegistryMapping.translate(List.of(cat, blocks), 1,
                key -> frontend.getOrDefault(key, -1)));
    }
    @Test void unmappedAndInvalidIdsFailClosed() {
        assertEquals(-1, JukeboxRegistryMapping.translate(List.of(), 0, key -> 5));
        assertEquals(-1, JukeboxRegistryMapping.translate(List.of(Key.key("custom:song")), 0, key -> -1));
        assertEquals(-1, JukeboxRegistryMapping.translate(List.of(Key.key("minecraft:cat")), -1, key -> 1));
    }
}
