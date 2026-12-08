package com.servermesh.common.world;

import java.util.List;

/**
 * Compact authoritative response after a block mutation.
 *
 * Local predicted mutations include the final Paper block states (including
 * both coordinates of paired structures), allowing Gateway to reconcile
 * before acknowledging the client sequence. Legacy responses may omit them.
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
