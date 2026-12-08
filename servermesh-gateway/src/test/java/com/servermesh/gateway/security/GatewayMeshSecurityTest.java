package com.servermesh.gateway.security;

import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.security.MeshAutoNodeSecurity;
import com.servermesh.common.security.MeshCertificateTools;
import com.servermesh.common.security.MeshEnrollmentProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import java.io.DataInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class GatewayMeshSecurityTest {
    @TempDir Path temp;

    private static ShardRoute route(String id) {
        return new ShardRoute(id, "http://127.0.0.1:25702",
                new RegionBounds(-100, 100, -100, 100));
    }

    @Test
    void autoEnrollmentCreatesLocalCaAndShardKeyWithoutHostCommands() throws Exception {
        GatewayMeshSecurity gateway = new GatewayMeshSecurity(temp, List.of(route("west")));
        // Regression: this was the exact 0.2.6.15 startup failure after resetting
        // gateway.json to its auto-mTLS defaults (empty sharedSecret).
        try (com.servermesh.gateway.node.NativeChunkDataServer data =
                     new com.servermesh.gateway.node.NativeChunkDataServer("",
                             java.util.Set.of("west"), new com.fasterxml.jackson.databind.ObjectMapper(),
                             false, gateway)) {
            assertNotNull(data);
        }
        assertNotNull(gateway.context());
        assertTrue(gateway.tokenFor("west").matches("[a-f0-9]{64}"));
        assertTrue(Files.isRegularFile(gateway.directory().resolve("ca-identity.p12")));
        assertTrue(Files.isRegularFile(gateway.directory().resolve("enrollment-tokens.json")));
        try (SSLServerSocket listener = (SSLServerSocket) gateway.context()
                .getServerSocketFactory().createServerSocket(0)) {
            listener.setEnabledProtocols(new String[]{"TLSv1.3"});
            listener.setWantClientAuth(true);
            CompletableFuture<Void> accepted = CompletableFuture.runAsync(() -> {
                try (SSLSocket peer = (SSLSocket) listener.accept()) {
                    peer.setSoTimeout(8000);
                    peer.startHandshake();
                    assertEquals(MeshEnrollmentProtocol.MAGIC,
                            new DataInputStream(peer.getInputStream()).readInt());
                    assertEquals("west", MeshEnrollmentProtocol.serve(peer,
                            gateway::tokenFor, gateway::issue));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            Path pluginData = temp.resolve("PaperPlugin");
            var clientTls = MeshAutoNodeSecurity.prepare(pluginData, "127.0.0.1",
                    listener.getLocalPort(), "west", gateway.tokenFor("west"));
            accepted.get(15, TimeUnit.SECONDS);
            assertTrue(Files.isRegularFile(pluginData.resolve("mesh-security/identity.p12")));
            assertTrue(Files.isRegularFile(pluginData.resolve("mesh-security/truststore.p12")));
            assertFalse(Files.exists(pluginData.resolve("mesh-security/ca-identity.p12")),
                    "never distribute CA signing private keys to a Paper container");
            try (SSLServerSocket mtls = (SSLServerSocket) gateway.context()
                    .getServerSocketFactory().createServerSocket(0)) {
                mtls.setEnabledProtocols(new String[]{"TLSv1.3"});
                mtls.setNeedClientAuth(true);
                CompletableFuture<Void> verified = CompletableFuture.runAsync(() -> {
                    try (SSLSocket peer = (SSLSocket) mtls.accept()) {
                        peer.startHandshake();
                        assertDoesNotThrow(() -> gateway.requireAuthorized(peer, "west"));
                        assertThrows(java.io.IOException.class,
                                () -> gateway.requireAuthorized(peer, "east"));
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                try (SSLSocket client = (SSLSocket) clientTls.getSocketFactory().createSocket(
                        "127.0.0.1", mtls.getLocalPort())) {
                    client.setEnabledProtocols(new String[]{"TLSv1.3"});
                    client.startHandshake();
                }
                verified.get(10, TimeUnit.SECONDS);
            }
        }
        // The Gateway persists the CA and enrollment token across restarts.
        GatewayMeshSecurity restarted = new GatewayMeshSecurity(temp,
                List.of(route("west"), route("east")));
        assertEquals(gateway.tokenFor("west"), restarted.tokenFor("west"));
        assertNotNull(restarted.tokenFor("east"));
        GatewayMeshSecurity removed = new GatewayMeshSecurity(temp, List.of(route("east")));
        assertNull(removed.tokenFor("west"), "removed shards must lose their enrollment keys");
        assertNotNull(removed.tokenFor("east"));
    }

    @Test
    void wrongTokenFailsEnrollmentWithoutIssuingCertificate() throws Exception {
        GatewayMeshSecurity gateway = new GatewayMeshSecurity(temp, List.of(route("west")));
        try (SSLServerSocket listener = (SSLServerSocket) gateway.context()
                .getServerSocketFactory().createServerSocket(0)) {
            listener.setWantClientAuth(true);
            CompletableFuture<Void> server = CompletableFuture.runAsync(() -> {
                try (SSLSocket peer = (SSLSocket) listener.accept()) {
                    peer.setSoTimeout(5000);
                    peer.startHandshake();
                    assertEquals(MeshEnrollmentProtocol.MAGIC,
                            new DataInputStream(peer.getInputStream()).readInt());
                    assertThrows(java.io.IOException.class,
                            () -> MeshEnrollmentProtocol.serve(peer, gateway::tokenFor, gateway::issue));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            assertThrows(Exception.class, () -> MeshEnrollmentProtocol.enroll(
                    "127.0.0.1", listener.getLocalPort(), "west",
                    MeshCertificateTools.randomToken(), MeshCertificateTools.keyPair(), null));
            server.get(10, TimeUnit.SECONDS);
            assertFalse(Files.readString(gateway.directory().resolve("issued-certs.json"))
                    .contains("west"), "invalid tokens must never create client certificates");
        }
    }
}
