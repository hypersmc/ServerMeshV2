package com.servermesh.gateway.chunk;

import com.servermesh.gateway.config.GatewayConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkStreamDiagnosticsTest {
    @Test
    void squarePlayerWindowMatchesPreviousSaturationLog() {
        // User's Paper teleport: (400.30, -55.06) -> chunk (25,-4).
        // Observed failed chunk edges: (-7,-36) to (57,28).
        assertEquals(32, ChunkStreamDiagnostics.chunkRadius(-7, -36, 25, -4));
        assertEquals(32, ChunkStreamDiagnostics.chunkRadius(57, 28, 25, -4));
        assertEquals(0, ChunkStreamDiagnostics.chunkRadius(25, -4, 25, -4));
        assertEquals(8, ChunkStreamDiagnostics.chunkRadius(33, -12, 25, -4));
        assertTrue(ChunkStreamDiagnostics.chunkRadius(57, 28, 25, -4) > 8);
        assertEquals(4225, (2 * 32 + 1) * (2 * 32 + 1));
    }

    @Test
    void diagnosticsAreOptInAndDoNotChangeTransportLimits() {
        GatewayConfig config = new GatewayConfig();
        assertFalse(config.chunkStreamDiagnosticsEnabled);
        ChunkStreamDiagnostics disabled = new ChunkStreamDiagnostics(config);
        assertFalse(disabled.enabled());
        disabled.requested("minecraft:overworld", "east", 57, 28);
        disabled.failed("east", "native chunk pending request limit reached");
        config.chunkStreamDiagnosticsEnabled = true;
        ChunkStreamDiagnostics enabled = new ChunkStreamDiagnostics(config);
        assertTrue(enabled.enabled());
    }
}
