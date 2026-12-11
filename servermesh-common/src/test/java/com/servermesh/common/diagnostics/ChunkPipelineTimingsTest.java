package com.servermesh.common.diagnostics;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ChunkPipelineTimingsTest {
    @Test
    void emitsOnlyAtBoundedIntervalsAndConvertsNanosecondsToMillis() {
        List<String> rows = new ArrayList<>();
        ChunkPipelineTimings timings = new ChunkPipelineTimings(true, "paper-capture",
                "east", rows::add, "Acquire", "Biomes");
        for (int n = 0; n < 127; n++) timings.record(1_500_000L, 750_000L);
        assertTrue(rows.isEmpty());
        timings.record(1_500_000L, 750_000L);
        assertEquals(1, rows.size());
        assertTrue(rows.get(0).contains("count=128"));
        assertTrue(rows.get(0).contains("avgAcquireMs=1.50"));
        assertTrue(rows.get(0).contains("avgBiomesMs=0.75"));
        for (int n = 0; n < 128; n++) timings.record(500_000L, 250_000L);
        assertEquals(2, rows.size());
        assertTrue(rows.get(1).contains("count=256"));
        assertTrue(rows.get(1).contains("avgAcquireMs=1.00"));
    }

    @Test
    void disabledModeNeverLogs() {
        List<String> rows = new ArrayList<>();
        ChunkPipelineTimings timings = new ChunkPipelineTimings(false,
                "native-paper", "east", rows::add, "Encode");
        for (int n = 0; n < 256; n++) timings.record(1);
        assertFalse(timings.enabled());
        assertTrue(rows.isEmpty());
    }

    @Test
    void wrongStageCountAndNegativeValuesAreRejectedBeforeRecording() {
        ChunkPipelineTimings timings = new ChunkPipelineTimings(true,
                "gateway", "west", ignored -> {}, "Decode", "Apply");
        assertThrows(IllegalArgumentException.class, () -> timings.record(1));
        assertThrows(IllegalArgumentException.class, () -> timings.record(1, -1));
        assertThrows(IllegalArgumentException.class, () ->
                new ChunkPipelineTimings(true, "empty", "east", ignored -> {}));
    }
}
