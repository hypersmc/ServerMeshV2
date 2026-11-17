package com.servermesh.common.blockentity;

/**
 * Response for a Paper-authoritative block entity update request.
 */
public record BlockEntityUpdateResponse(
        boolean ok,
        String message,
        BlockEntitySnapshot snapshot,
        boolean stale
) {
    public BlockEntityUpdateResponse(boolean ok, String message, BlockEntitySnapshot snapshot) {
        this(ok, message, snapshot, false);
    }

    public static BlockEntityUpdateResponse ok(BlockEntitySnapshot snapshot) {
        return new BlockEntityUpdateResponse(true, "ok", snapshot, false);
    }

    public static BlockEntityUpdateResponse fail(String message) {
        return new BlockEntityUpdateResponse(false, message == null ? "failed" : message, null, false);
    }

    public static BlockEntityUpdateResponse stale(BlockEntitySnapshot snapshot, String message) {
        return new BlockEntityUpdateResponse(false, message == null ? "stale block entity revision" : message, snapshot, true);
    }
}