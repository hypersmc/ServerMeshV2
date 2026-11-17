package com.servermesh.common.world;

/** Shard response after a block mutation. The snapshot is the authoritative chunk after the mutation. */
public record BlockMutationResponse(
        boolean ok,
        String message,
        ChunkSnapshot snapshot
) {
    public static BlockMutationResponse ok(String message, ChunkSnapshot snapshot) {
        return new BlockMutationResponse(true, message, snapshot);
    }

    public static BlockMutationResponse fail(String message) {
        return new BlockMutationResponse(false, message, null);
    }
}