package com.servermesh.gateway.node;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.ChunkBlock;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.ChunkSnapshotBinaryCodec;
import com.servermesh.common.world.NativeChunkDataProtocol;
import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeChunkTcpTransportTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SECRET = "test-only-not-for-production-0123456789abcdef";
    private static final ShardRoute WEST = new ShardRoute("west", "http://127.0.0.1:1",
            new RegionBounds(-30000000, 30000000, -30000000, 30000000));

    @Test
    void servesCachedFullChunkWithoutUsingHttp() throws Exception {
        int port = freePort();
        NativeChunkDataServer nativeChunks = new NativeChunkDataServer(SECRET, Set.of("west"), MAPPER);
        PersistentTransportServer control = new PersistentTransportServer(MAPPER,
                new PersistentNodeRegistry(), "127.0.0.1", port);
        control.setNativeChunkDataServer(nativeChunks);
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<Throwable> error = new AtomicReference<>();
        control.start();
        try {
            Thread paper = new Thread(() -> {
                try (Socket socket = new Socket("127.0.0.1", port)) {
                    DataInputStream in = new DataInputStream(socket.getInputStream());
                    DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                    NativeChunkDataProtocol.clientHandshake(in, out, "west", SECRET);
                    NativeChunkDataProtocol.Request request = NativeChunkDataProtocol.readRequest(in);
                    requests.incrementAndGet();
                    assertEquals("minecraft:overworld", request.dimension());
                    assertEquals(-2, request.chunkX());
                    assertEquals(3, request.chunkZ());
                    byte[] frame = ChunkSnapshotBinaryCodec.encode(sample(), MAPPER);
                    NativeChunkDataProtocol.writeResponse(out, request.id(), frame, null);
                    out.flush();
                    // Keep this data socket alive until the gateway shuts it down.
                    in.read();
                } catch (IOException e) {
                    // EOF/close is expected during test cleanup.
                } catch (Throwable t) {
                    error.set(t);
                }
            }, "test-paper-native-chunks");
            paper.setDaemon(true);
            paper.start();

            awaitConnected(nativeChunks, "west");
            HttpMeshNodeClient gateway = new HttpMeshNodeClient(MAPPER);
            gateway.useNativeChunkTransport(nativeChunks, 5000);
            assertEquals(sample(), gateway.chunkSnapshot(WEST, -2, 3));
            assertEquals(sample(), gateway.chunkSnapshot(WEST, -2, 3));
            assertEquals(1, requests.get(), "the gateway must use its existing cache");
            assertEquals(null, error.get(), "Paper mock had no errors");
            gateway.close();
        } finally {
            control.close();
        }
    }

    @Test
    void rejectsIncorrectSharedSecretWithoutRegisteringShard() throws Exception {
        int port = freePort();
        NativeChunkDataServer nativeChunks = new NativeChunkDataServer(SECRET, Set.of("west"), MAPPER);
        PersistentTransportServer control = new PersistentTransportServer(MAPPER,
                new PersistentNodeRegistry(), "127.0.0.1", port);
        control.setNativeChunkDataServer(nativeChunks);
        control.start();
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            assertThrows(IOException.class, () ->
                    NativeChunkDataProtocol.clientHandshake(in, out, "west",
                            "deliberately-incorrect-secret-1234567890"));
            assertFalse(nativeChunks.isConnected("west"));
        } finally {
            control.close();
        }
    }

    private static ChunkSnapshot sample() {
        return new ChunkSnapshot("west", "minecraft:overworld", -2, 3,
                List.of(), List.of(new ChunkBlock(-31, 65, 50, "minecraft:grass_block[snowy=false]")),
                List.of(), List.of());
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void awaitConnected(NativeChunkDataServer server, String shard) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!server.isConnected(shard) && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(server.isConnected(shard), "native chunk channel did not connect");
    }
}
