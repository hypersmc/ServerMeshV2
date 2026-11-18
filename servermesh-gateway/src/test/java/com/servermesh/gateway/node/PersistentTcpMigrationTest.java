package com.servermesh.gateway.node;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.protocol.Ack;
import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.BlockMutationRequest;
import com.servermesh.common.world.BlockMutationResponse;
import com.servermesh.common.world.ChunkBlock;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.nodeapi.MeshNodeEndpoints;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PersistentTcpMigrationTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    // Deliberately unreachable HTTP endpoint: successful operations MUST use TCP.
    private static final ShardRoute SHARD = new ShardRoute("west", "http://127.0.0.1:1",
            new RegionBounds(-30000000, 30000000, -30000000, 30000000));

    @Test
    void prewarmAndMutationUseTcpAndRetainAuthoritativeGatewayCache() throws Exception {
        int port = freePort();
        PersistentTransportServer transport = new PersistentTransportServer(
                MAPPER, new PersistentNodeRegistry(), "127.0.0.1", port);
        GatewayConfig config = new GatewayConfig();
        config.persistentTransportUseForPrewarm = true;
        config.persistentTransportUseForBlockMutations = true;
        HttpMeshNodeClient caching = new HttpMeshNodeClient(MAPPER);
        AtomicInteger prewarms = new AtomicInteger();
        AtomicInteger mutations = new AtomicInteger();
        CountDownLatch prewarmed = new CountDownLatch(1);
        AtomicReference<Throwable> nodeFailure = new AtomicReference<>();
        transport.start();
        Thread node = new Thread(() -> {
            try (Socket socket = new Socket("127.0.0.1", port);
                 BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
                out.write(MAPPER.writeValueAsString(Map.of("type", "HELLO", "shardId", "west",
                        "body", Map.of("backend", "test-node", "protocol", "servermesh-jsonl-request-reply-v2"))));
                out.newLine();
                out.flush();
                String line;
                while ((line = in.readLine()) != null) {
                    JsonNode request = MAPPER.readTree(line);
                    String operation = request.path("operation").asText();
                    Object body;
                    if (MeshNodeEndpoints.PREWARM_CHUNKS.equals(operation)) {
                        prewarms.incrementAndGet();
                        prewarmed.countDown();
                        body = Ack.ok("prewarm accepted");
                    } else if (MeshNodeEndpoints.BLOCK_MUTATE.equals(operation)) {
                        mutations.incrementAndGet();
                        body = BlockMutationResponse.ok("mutated",
                                new ChunkSnapshot("west", "minecraft:overworld", -2, 3,
                                        List.of(), List.of(new ChunkBlock(-31, 65, 50, "minecraft:stone")),
                                        List.of(), List.of()));
                    } else {
                        throw new IOException("unexpected operation " + operation);
                    }
                    out.write(MAPPER.writeValueAsString(Map.of(
                            "type", "REPLY", "shardId", "west",
                            "replyTo", request.path("messageId").asText(), "body", body)));
                    out.newLine();
                    out.flush();
                }
            } catch (IOException ignored) {
                // Shutdown closes the test socket.
            } catch (Throwable t) {
                nodeFailure.set(t);
            }
        }, "mock-paper-tcp");
        node.setDaemon(true);
        node.start();

        try (PersistentRequestReplyMeshNodeClient gateway =
                     new PersistentRequestReplyMeshNodeClient(MAPPER, caching, transport, config)) {
            awaitConnected(transport);
            gateway.prewarm(SHARD, new PrewarmChunksRequest(-31, 50, 1));
            assertTrue(prewarmed.await(3, TimeUnit.SECONDS));
            BlockMutationRequest mutation = new BlockMutationRequest(UUID.randomUUID(), 7L,
                    BlockMutationRequest.PLACE, -31, 65, 50, "minecraft:stone",
                    "UP", 0f, 0f, 0f, 0f, false, false);
            BlockMutationResponse response = gateway.mutateBlock(SHARD, mutation);
            assertTrue(response.ok());
            assertEquals(1, mutations.get());
            assertEquals(1, prewarms.get());
            // A cache miss here would try HTTP port 1 and fail.
            assertEquals(response.snapshot(), gateway.chunkSnapshot(SHARD, -2, 3));
            assertNull(nodeFailure.get());
        } finally {
            transport.close();
        }
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void awaitConnected(PersistentTransportServer transport) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!transport.hasSession("west") && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(transport.hasSession("west"), "mock shard did not connect");
    }
}
