package com.servermesh.common.world;

/** A full-chunk vertical layer. fromY is inclusive, toY is exclusive. */
public record BlockLayer(
        int fromY,
        int toY,
        String block
) {}