package com.servermesh.gateway.node;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Native framed chunk protocol roundtrip. TLS identity/handshake is tested
 * independently in MeshTlsHandshakeTest; binary frames ride inside that TLS
 * socket with their original per-channel HMAC as defense in depth.
 */
class NativeChunkTcpTransportTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SECRET = "test-only-not-for-production-0123456789abcdef";

    @Test
    void nativeChunkRequestResponseRoundTripsWithAuthenticHmacAndBinaryCodec() throws Exception {
        try (ServerSocket listener = new ServerSocket(0)) {
            CompletableFuture<Void> handled = CompletableFuture.runAsync(() -> {
                try (Socket conn = listener.accept()) {
                    conn.setSoTimeout(3000);
                    DataInputStream in = new DataInputStream(conn.getInputStream());
                    DataOutputStream out = new DataOutputStream(conn.getOutputStream());
                    assertEquals(NativeChunkDataProtocol.MAGIC, in.readInt());
                    assertEquals("west", NativeChunkDataProtocol.serverHandshake(in, out, SECRET));
                    NativeChunkDataProtocol.Request req = NativeChunkDataProtocol.readRequest(in);
                    assertEquals("minecraft:overworld", req.dimension());
                    assertEquals(-2, req.chunkX());
                    assertEquals(3, req.chunkZ());
                    NativeChunkDataProtocol.writeResponse(out, req.id(),
                            ChunkSnapshotBinaryCodec.encode(sample(), MAPPER), null);
                    out.flush();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            try (Socket client = new Socket("127.0.0.1", listener.getLocalPort())) {
                client.setSoTimeout(3000);
                DataInputStream in = new DataInputStream(client.getInputStream());
                DataOutputStream out = new DataOutputStream(client.getOutputStream());
                NativeChunkDataProtocol.clientHandshake(in, out, "west", SECRET);
                NativeChunkDataProtocol.writeRequest(out, 23L, "minecraft:overworld", -2, 3);
                out.flush();
                NativeChunkDataProtocol.Response reply = NativeChunkDataProtocol.readResponse(in);
                assertEquals(23L, reply.id());
                assertNull(reply.error());
                assertEquals(sample(), ChunkSnapshotBinaryCodec.decode(reply.payload(), MAPPER));
            }
            handled.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void incorrectHmacFailsBeforeAnyChunkRequestIsAccepted() throws Exception {
        try (ServerSocket listener = new ServerSocket(0)) {
            CompletableFuture<Void> handled = CompletableFuture.runAsync(() -> {
                try (Socket conn = listener.accept()) {
                    conn.setSoTimeout(3000);
                    DataInputStream in = new DataInputStream(conn.getInputStream());
                    DataOutputStream out = new DataOutputStream(conn.getOutputStream());
                    assertEquals(NativeChunkDataProtocol.MAGIC, in.readInt());
                    assertThrows(IOException.class,
                            () -> NativeChunkDataProtocol.serverHandshake(in, out, SECRET));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            try (Socket client = new Socket("127.0.0.1", listener.getLocalPort())) {
                client.setSoTimeout(3000);
                DataInputStream in = new DataInputStream(client.getInputStream());
                DataOutputStream out = new DataOutputStream(client.getOutputStream());
                assertThrows(IOException.class, () -> NativeChunkDataProtocol.clientHandshake(
                        in, out, "west", "deliberately-incorrect-secret-1234567890"));
            }
            handled.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void automaticPerShardKeyWorksWithoutGlobalNativeSecret() throws Exception {
        String westPairingToken = "0123456789abcdef".repeat(4);
        try (ServerSocket listener = new ServerSocket(0)) {
            CompletableFuture<Void> handled = CompletableFuture.runAsync(() -> {
                try (Socket conn = listener.accept()) {
                    conn.setSoTimeout(3000);
                    DataInputStream in = new DataInputStream(conn.getInputStream());
                    DataOutputStream out = new DataOutputStream(conn.getOutputStream());
                    assertEquals(NativeChunkDataProtocol.MAGIC, in.readInt());
                    String shard = NativeChunkDataProtocol.serverHandshake(in, out,
                            id -> "west".equals(id) ? westPairingToken : null);
                    assertEquals("west", shard);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            try (Socket client = new Socket("127.0.0.1", listener.getLocalPort())) {
                client.setSoTimeout(3000);
                NativeChunkDataProtocol.clientHandshake(
                        new DataInputStream(client.getInputStream()),
                        new DataOutputStream(client.getOutputStream()),
                        "west", westPairingToken);
            }
            handled.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void manualNativeClientCannotUseEmptySharedSecret() {
        assertThrows(IllegalArgumentException.class, () ->
                new NativeChunkDataServer("", java.util.Set.of("west"), MAPPER, false));
    }

    private static ChunkSnapshot sample() {
        return new ChunkSnapshot("west", "minecraft:overworld", -2, 3,
                List.of(), List.of(new ChunkBlock(-31, 65, 50, "minecraft:grass_block[snowy=false]")),
                List.of(), List.of());
    }
}
