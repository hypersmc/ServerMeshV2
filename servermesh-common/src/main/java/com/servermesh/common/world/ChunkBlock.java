package com.servermesh.common.world;

/** A single absolute block override inside a semantic chunk snapshot. */
public record ChunkBlock(
        int blockX,
        int y,
        int blockZ,
        String block
) {}