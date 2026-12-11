package com.servermesh.common.world;

import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class BootstrapProfileProtocolTest {
    private static final String KEY = "13d59f64e22f413b983bd8c8c0242a5b3027eac52f2392ee9c45d19a20bc9517";
    private static final String PROFILE = "{\"shardId\":\"east\",\"seed\":-123456789}";

    @Test
    void authenticatedProfileRoundTripsOnSingleUseSocket() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<Void> handled = CompletableFuture.runAsync(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(3000);
                    assertEquals(BootstrapProfileProtocol.MAGIC,
                            new java.io.DataInputStream(socket.getInputStream()).readInt());
                    String shard = BootstrapProfileProtocol.serve(socket,
                            Map.of("east", KEY), ignored -> PROFILE.getBytes(StandardCharsets.UTF_8));
                    assertEquals("east", shard);
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            try (Socket client = new Socket("127.0.0.1", server.getLocalPort())) {
                client.setSoTimeout(3000);
                assertEquals(PROFILE, new String(BootstrapProfileProtocol.fetch(client, "east", KEY),
                        StandardCharsets.UTF_8));
            }
            handled.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void wrongSecretCannotFetchProfile() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<Void> handled = CompletableFuture.runAsync(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(3000);
                    assertEquals(BootstrapProfileProtocol.MAGIC,
                            new java.io.DataInputStream(socket.getInputStream()).readInt());
                    assertThrows(java.io.IOException.class, () ->
                            BootstrapProfileProtocol.serve(socket, Map.of("east", KEY),
                                    ignored -> PROFILE.getBytes(StandardCharsets.UTF_8)));
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            try (Socket client = new Socket("127.0.0.1", server.getLocalPort())) {
                client.setSoTimeout(3000);
                assertThrows(java.io.IOException.class, () -> BootstrapProfileProtocol.fetch(client,
                        "east", "6f34fe9846e0ca8759c9c354c43ff705ba0188a4b4a1f4a76f1f2fe1a32e3304"));
            }
            handled.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void invalidSecretsCannotInitializeAuth() {
        assertThrows(IllegalArgumentException.class,
                () -> BootstrapProfileProtocol.validateSecret("short"));
        assertDoesNotThrow(() -> BootstrapProfileProtocol.validateSecret(KEY));
    }
}
