package com.servermesh.paper.chunk;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntPredicate;

/**
 * Computes the vertical spans containing possible non-air blocks.
 *
 * Bukkit's ChunkSnapshot.isSectionEmpty(int) is indexed from the world's
 * minimum build height, not by the signed world section Y value. Clipping is
 * done in absolute block Y so non-section-aligned snapshot bounds remain safe.
 * Biome sampling is deliberately independent from this block scan.
 */
public final class ChunkSectionScanPlan {
    private ChunkSectionScanPlan() { }

    public record Span(int minY, int maxYInclusive) {
        public Span {
            if (maxYInclusive < minY) throw new IllegalArgumentException("Invalid section span");
        }

        public int blockLayers() {
            return maxYInclusive - minY + 1;
        }
    }

    public static List<Span> full(int minY, int maxYInclusive) {
        if (maxYInclusive < minY) return List.of();
        return List.of(new Span(minY, maxYInclusive));
    }

    /**
     * Return only non-empty (or partial) section portions in the requested
     * inclusive range. sectionEmpty receives indices from worldMinY.
     */
    public static List<Span> nonEmpty(int worldMinY, int minY, int maxYInclusive,
                                      IntPredicate sectionEmpty) {
        if (maxYInclusive < minY) return List.of();
        if (minY < worldMinY) throw new IllegalArgumentException("minY below worldMinY");
        List<Span> spans = new ArrayList<>();
        int y = minY;
        while (y <= maxYInclusive) {
            int sectionIndex = Math.floorDiv(y - worldMinY, 16);
            long exclusiveSectionTop = (long) worldMinY + (long) (sectionIndex + 1) * 16L;
            int sectionMax = (int) Math.min((long) maxYInclusive, exclusiveSectionTop - 1);
            if (!sectionEmpty.test(sectionIndex)) {
                spans.add(new Span(y, sectionMax));
            }
            if (sectionMax == Integer.MAX_VALUE) break;
            y = sectionMax + 1;
        }
        return List.copyOf(spans);
    }
}
