package com.servermesh.common.world;

import java.util.List;

/**
 * Read-only identity of the world currently loaded by a shard. The seed and
 * generator come from the running world, not server.properties.
 *
 * The enabled datapack names detect pack-set drift, but are not a cryptographic
 * verification of pack contents or of arbitrary custom worldgen settings.
 */
public record WorldIdentity(
        String minecraftVersion,
        String dimension,
        String environment,
        long seed,
        int minY,
        int maxY,
        String generator,
        List<String> enabledDatapacks
) {
    public WorldIdentity {
        dimension = MeshDimension.normalize(dimension);
        enabledDatapacks = enabledDatapacks == null
                ? List.of()
                : enabledDatapacks.stream().sorted().distinct().toList();
    }
}
