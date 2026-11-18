package com.servermesh.gateway.node;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.ChunkBlock;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.ChunkSnapshotBinaryCodec;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HttpBinaryChunkTransportTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void gatewayReceivesPalettedChunkOverHttpAndCachesIt() throws Exception {
        ChunkSnapshot chunk = sample();
        byte[] binary = ChunkSnapshotBinaryCodec.encode(chunk, MAPPER);
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = makeServer();
        server.createContext("/chunkSnapshotBinary", ex -> {
            calls.incrementAndGet();
            send(ex, 200, ChunkSnapshotBinaryCodec.CONTENT_TYPE, binary);
        });
        server.start();
        try {
            HttpMeshNodeClient gateway = new HttpMeshNodeClient(MAPPER, true);
            ShardRoute shard = route(server);
            assertEquals(chunk, gateway.chunkSnapshot(shard, -2, 3));
            assertEquals(chunk, gateway.chunkSnapshot(shard, -2, 3));
            assertEquals(1, calls.get(), "duplicate chunk should hit gateway cache");
            gateway.close();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void oldPaperEndpoint404FallsBackToJson() throws Exception {
        ChunkSnapshot chunk = sample();
        AtomicInteger binaryCalls = new AtomicInteger();
        AtomicInteger jsonCalls = new AtomicInteger();
        HttpServer server = makeServer();
        server.createContext("/chunkSnapshotBinary", ex -> {
            binaryCalls.incrementAndGet();
            send(ex, 404, "text/plain", "not found".getBytes(StandardCharsets.UTF_8));
        });
        server.createContext("/chunkSnapshot", ex -> {
            jsonCalls.incrementAndGet();
            send(ex, 200, "application/json", MAPPER.writeValueAsBytes(chunk));
        });
        server.start();
        try {
            HttpMeshNodeClient gateway = new HttpMeshNodeClient(MAPPER, true);
            assertEquals(chunk, gateway.chunkSnapshot(route(server), -2, 3));
            assertEquals(1, binaryCalls.get());
            assertEquals(1, jsonCalls.get());
            gateway.close();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void corruptBinaryPayloadNeverFallsBackToJson() throws Exception {
        byte[] binary = ChunkSnapshotBinaryCodec.encode(sample(), MAPPER);
        binary[binary.length - 1] ^= 1; // corrupt CRC footer
        AtomicInteger jsonCalls = new AtomicInteger();
        HttpServer server = makeServer();
        server.createContext("/chunkSnapshotBinary", ex ->
                send(ex, 200, ChunkSnapshotBinaryCodec.CONTENT_TYPE, binary));
        server.createContext("/chunkSnapshot", ex -> {
            jsonCalls.incrementAndGet();
            send(ex, 200, "application/json", MAPPER.writeValueAsBytes(sample()));
        });
        server.start();
        try {
            HttpMeshNodeClient gateway = new HttpMeshNodeClient(MAPPER, true);
            assertThrows(IOException.class, () -> gateway.chunkSnapshot(route(server), -2, 3));
            assertEquals(0, jsonCalls.get(), "corrupted data must not cause extra Paper work");
            gateway.close();
        } finally {
            server.stop(0);
        }
    }

    private static ChunkSnapshot sample() {
        return new ChunkSnapshot("west", "minecraft:overworld", -2, 3,
                List.of(), List.of(new ChunkBlock(-31, 65, 50, "minecraft:grass_block[snowy=false]")),
                List.of(), List.of());
    }

    private static HttpServer makeServer() throws IOException {
        return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    private static ShardRoute route(HttpServer server) {
        return new ShardRoute("west", "http://127.0.0.1:" + server.getAddress().getPort(),
                new RegionBounds(-30000000, 30000000, -30000000, 30000000));
    }

    private static void send(com.sun.net.httpserver.HttpExchange ex, int status, String type, byte[] data)
            throws IOException {
        try (ex) {
            ex.getRequestBody().readAllBytes();
            ex.getResponseHeaders().set("Content-Type", type);
            ex.sendResponseHeaders(status, data.length);
            ex.getResponseBody().write(data);
        }
    }
}
