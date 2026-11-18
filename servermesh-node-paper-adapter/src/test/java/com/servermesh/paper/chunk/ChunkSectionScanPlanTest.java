package com.servermesh.paper.chunk;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkSectionScanPlanTest {
    @Test
    void neverSkipsNonEmptySectionsAcrossModernOverworldHeight() {
        // Bukkit's isSectionEmpty argument is an index relative to -64,
        // not a signed world section Y coordinate.
        Set<Integer> seenIndices = new HashSet<>();
        List<ChunkSectionScanPlan.Span> spans = ChunkSectionScanPlan.nonEmpty(
                -64, -64, 319, index -> {
                    seenIndices.add(index);
                    return index >= 10; // upper world is sky
                });
        assertEquals(24, seenIndices.size());
        assertTrue(seenIndices.contains(0));
        assertTrue(seenIndices.contains(23));
        assertEquals(10, spans.size());
        assertEquals(new ChunkSectionScanPlan.Span(-64, -49), spans.get(0));
        assertEquals(new ChunkSectionScanPlan.Span(80, 95), spans.get(9));
        assertEquals(160, spans.stream().mapToInt(ChunkSectionScanPlan.Span::blockLayers).sum());
    }

    @Test
    void preservesNonAlignedCustomSnapshotBounds() {
        List<ChunkSectionScanPlan.Span> spans = ChunkSectionScanPlan.nonEmpty(
                -64, -53, 46, index -> index == 1 || index == 4);
        assertEquals(List.of(
                new ChunkSectionScanPlan.Span(-53, -49),
                new ChunkSectionScanPlan.Span(-32, -17),
                new ChunkSectionScanPlan.Span(-16, -1),
                new ChunkSectionScanPlan.Span(16, 31),
                new ChunkSectionScanPlan.Span(32, 46)
        ), spans);
    }

    @Test
    void keepsCaveBlocksAndIsolatedSolidSections() {
        List<ChunkSectionScanPlan.Span> spans = ChunkSectionScanPlan.nonEmpty(
                -64, -64, 63, index -> index != 2 && index != 6);
        assertEquals(List.of(
                new ChunkSectionScanPlan.Span(-32, -17),
                new ChunkSectionScanPlan.Span(32, 47)
        ), spans);
    }

    @Test
    void allEmptySectionsYieldNoBlockProbesButBiomesAreNotPartOfTheScan() {
        assertTrue(ChunkSectionScanPlan.nonEmpty(-64, -64, 319, i -> true).isEmpty());
        assertEquals(List.of(new ChunkSectionScanPlan.Span(-64, 319)),
                ChunkSectionScanPlan.full(-64, 319));
    }

    @Test
    void handlesNetherAndEmptyRange() {
        assertEquals(8, ChunkSectionScanPlan.nonEmpty(0, 0, 127, i -> false).size());
        assertTrue(ChunkSectionScanPlan.nonEmpty(-64, 30, 29, i -> false).isEmpty());
        assertTrue(ChunkSectionScanPlan.full(30, 29).isEmpty());
    }
}
