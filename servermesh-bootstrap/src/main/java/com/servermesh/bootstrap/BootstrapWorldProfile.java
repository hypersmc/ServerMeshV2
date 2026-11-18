package com.servermesh.bootstrap;

import java.util.List;

/** Only the allowed shard/world identity; contains no Gateway routes or secrets. */
public record BootstrapWorldProfile(
        String profileId,
        String revision,
        String shardId,
        String minecraftVersion,
        String dimension,
        String environment,
        long seed,
        int minY,
        int maxY,
        String generator,
        List<String> enabledDatapacks
) {
    public BootstrapWorldProfile {
        enabledDatapacks = enabledDatapacks == null
                ? List.of() : enabledDatapacks.stream().distinct().sorted().toList();
    }
}
