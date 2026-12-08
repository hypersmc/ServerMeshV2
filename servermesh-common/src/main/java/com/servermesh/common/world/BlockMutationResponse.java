package com.servermesh.common.world;

import java.util.List;

/**
 * Compact authoritative response after a block mutation.
 *
 * Ordinary actions require only an ACK; a client-predicted door interaction
 * additionally includes the final two Paper block states so Gateway can
 * reconcile the prediction BEFORE acknowledging the client's sequence.
 */
public record BlockMutationResponse(
        boolean ok,
        String message,
        ChunkSnapshot snapshot,
        List<BlockDelta> authoritativeBlocks
) {
    public BlockMutationResponse {
        authoritativeBlocks = authoritativeBlocks == null ? List.of() : List.copyOf(authoritativeBlocks);
    }

    /** Source-compatible with existing compact/full-snapshot call sites. */
    public BlockMutationResponse(boolean ok, String message, ChunkSnapshot snapshot) {
        this(ok, message, snapshot, List.of());
    }

    public static BlockMutationResponse ok(String message, ChunkSnapshot snapshot) {
        return new BlockMutationResponse(true, message, snapshot);
    }

    public static BlockMutationResponse ok(String message, ChunkSnapshot snapshot, List<BlockDelta> blocks) {
        return new BlockMutationResponse(true, message, snapshot, blocks);
    }

    public static BlockMutationResponse fail(String message) {
        return new BlockMutationResponse(false, message, null);
    }
}
