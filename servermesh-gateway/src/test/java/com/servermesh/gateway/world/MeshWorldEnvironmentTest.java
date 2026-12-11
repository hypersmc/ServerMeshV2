package com.servermesh.gateway.world;

import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.routing.ShardRoute;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MeshWorldEnvironmentTest {
    private static ShardRoute route(String name) {
        return new ShardRoute(name, "", new RegionBounds(0, 100, 0, 100), "minecraft:overworld");
    }

    @Test void defaultSourceIsFixedByConfigurationOrder() {
        var west = route("west");
        var east = route("east");
        assertSame(west, MeshWorldEnvironment.selectLeader(List.of(west, east), null));
        assertSame(east, MeshWorldEnvironment.selectLeader(List.of(west, east), "east"));
        assertThrows(IllegalArgumentException.class, () -> MeshWorldEnvironment.selectLeader(List.of(west, east), "missing"));
    }
}
