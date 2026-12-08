package com.servermesh.gateway.node;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.BlockMutationRequest;
import com.servermesh.common.world.NativeChunkDataProtocol;
import com.servermesh.gateway.config.GatewayConfig;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Regression: no internal API operation is allowed to retry through HTTP. */
class PersistentTcpMigrationTest {
    private static final ShardRoute SHARD = new ShardRoute("west", "http://127.0.0.1:1",
            new RegionBounds(-30000000, 30000000, -30000000, 30000000));
    private static final String SECRET = "test-only-not-for-production-0123456789abcdef";

    @Test
    void disconnectedNodeCannotFallbackToUnreachableHttpEndpoint() throws Exception {
        GatewayConfig config = new GatewayConfig();
        assertEquals("tcp-only", config.nodeTransport);
        assertTrue(config.chunkSnapshotBinaryTransportEnabled);
        assertFalse(config.persistentTransportRequestReplyFallbackToHttp);
        assertFalse(config.persistentTransportHealthFallbackToHttp);

        ObjectMapper mapper = new ObjectMapper();
        PersistentNodeRegistry statuses = new PersistentNodeRegistry();
        PersistentTransportServer control = new PersistentTransportServer(mapper, statuses, "127.0.0.1", 25700);
        NativeChunkDataServer chunks = new NativeChunkDataServer(SECRET, Set.of("west"), mapper);
        try (TcpOnlyMeshNodeClient gateway = new TcpOnlyMeshNodeClient(control, chunks, statuses, config)) {
            assertFalse(gateway.health(SHARD, Duration.ofMillis(200)));
            BlockMutationRequest mutation = new BlockMutationRequest(UUID.randomUUID(), 7L,
                    BlockMutationRequest.PLACE, -31, 65, 50, "minecraft:stone",
                    "UP", 0f, 0f, 0f, 0f, false, false);
            IOException denied = assertThrows(IOException.class, () -> gateway.mutateBlock(SHARD, mutation));
            assertTrue(denied.getMessage().contains("refusing HTTP fallback"));
            assertFalse(mutation.includeSnapshot(), "ordinary mutations use compact ACK replies");
            assertEquals(0, gateway.invalidateShard("west"));
        } finally {
            control.close();
            chunks.close();
        }
    }

    @Test
    void portalPreviewExplicitlyRequestsFullSnapshot() {
        BlockMutationRequest request = new BlockMutationRequest(UUID.randomUUID(), 8L,
                BlockMutationRequest.INTERACT, "minecraft:overworld", 8, 64, 8,
                "minecraft:lever", "UP", 0f, 0f, 0f, 0f, false, false, true);
        assertTrue(request.includeSnapshot());
    }
}
