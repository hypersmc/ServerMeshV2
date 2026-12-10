package com.servermesh.common.world;

import java.util.UUID;

/** Gateway-to-shard request for an authoritative block mutation. */
public record BlockMutationRequest(
        UUID playerId,
        long sequence,
        String action,
        String dimension,
        int blockX,
        int y,
        int blockZ,
        String block,
        /** Client clicked face, if known. Used by backend adapters for vanilla-like placement. */
        String blockFace,
        /** Player yaw at placement time. Used by backend adapters for orientation-sensitive blocks. */
        float playerYaw,
        /** Client cursor X inside the clicked block (0..1). Used for slabs/trapdoors/stairs. */
        float cursorX,
        /** Client cursor Y inside the clicked block (0..1). Used for slabs/trapdoors/stairs. */
        float cursorY,
        /** Client cursor Z inside the clicked block (0..1). Used for slabs/trapdoors/stairs. */
        float cursorZ,
        /** True when the client reported that the hit happened from inside a block. */
        boolean insideBlock,
        /** Whether the authoritative shard should let the broken block create normal drops (non-creative). */
        boolean dropItems,
        /** Only special through-portal preview operations need a full snapshot reply. */
        boolean includeSnapshot,
        /** MAIN_HAND / OFF_HAND for Paper-owned authoritative placement. */
        String placementHand,
        /** Paper owns the real CraftPlayer inventory: validate/consume placement, or use native player break. */
        boolean paperInventoryAuthority
) {
    public static final String BREAK = "BREAK";
    public static final String PLACE = "PLACE";
    /** Read-only final state capture following native Paper use; never mutates gameplay. */
    public static final String CAPTURE_NATIVE_STATE = "CAPTURE_NATIVE_STATE";
    /** Right-click/use an existing block, for example lever/button/door/trapdoor/fence gate. */
    public static final String INTERACT = "INTERACT";

    /** Preserve old wire/constructor contract for legacy callers and tests. */
    public BlockMutationRequest(UUID playerId, long sequence, String action, String dimension,
                                int blockX, int y, int blockZ, String block, String blockFace,
                                float playerYaw, float cursorX, float cursorY, float cursorZ,
                                boolean insideBlock, boolean dropItems, boolean includeSnapshot) {
        this(playerId, sequence, action, dimension, blockX, y, blockZ, block, blockFace,
                playerYaw, cursorX, cursorY, cursorZ, insideBlock, dropItems,
                includeSnapshot, "", false);
    }

    public BlockMutationRequest(UUID playerId,
                                long sequence,
                                String action,
                                String dimension,
                                int blockX,
                                int y,
                                int blockZ,
                                String block,
                                String blockFace,
                                float playerYaw,
                                float cursorX,
                                float cursorY,
                                float cursorZ,
                                boolean insideBlock,
                                boolean dropItems) {
        this(playerId, sequence, action, dimension, blockX, y, blockZ, block, blockFace,
                playerYaw, cursorX, cursorY, cursorZ, insideBlock, dropItems, false);
    }

    public BlockMutationRequest(UUID playerId,
                                long sequence,
                                String action,
                                int blockX,
                                int y,
                                int blockZ,
                                String block,
                                String blockFace,
                                float playerYaw,
                                float cursorX,
                                float cursorY,
                                float cursorZ,
                                boolean insideBlock,
                                boolean dropItems) {
        this(playerId, sequence, action, MeshDimension.OVERWORLD, blockX, y, blockZ, block, blockFace,
                playerYaw, cursorX, cursorY, cursorZ, insideBlock, dropItems, false);
    }

    public BlockMutationRequest {
        dimension = MeshDimension.normalize(dimension);
        placementHand = placementHand == null ? "" : placementHand;
    }
}
