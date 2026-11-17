package com.servermesh.common.blockentity;

/**
 * Response for a block entity lookup/open request.
 */
public record BlockEntityResponse(
        boolean ok,
        String message,
        BlockEntitySnapshot snapshot
) {
    public static BlockEntityResponse ok(BlockEntitySnapshot snapshot) {
        return new BlockEntityResponse(true, "ok", snapshot);
    }

    public static BlockEntityResponse fail(String message) {
        return new BlockEntityResponse(false, message == null ? "failed" : message, null);
    }
}