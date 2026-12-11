package com.servermesh.common.security;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class MeshTlsHandshakeTest {
    @TempDir Path temp;

    private static SSLContext sslContext(Path keyStore, Path trustStore, String password) throws Exception {
        KeyStore identity = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(keyStore)) {
            identity.load(input, password.toCharArray());
        }
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(identity, password.toCharArray());
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(trustStore)) {
            trust.load(input, password.toCharArray());
        }
        TrustManagerFactory trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trusted.init(trust);
        SSLContext ssl = SSLContext.getInstance("TLSv1.3");
        ssl.init(keys.getKeyManagers(), trusted.getTrustManagers(), new java.security.SecureRandom());
        return ssl;
    }

    private Path createEphemeralCerts() throws Exception {
        Path generator = Path.of("..", "scripts", "generate-mesh-mtls.sh").toAbsolutePath().normalize();
        Assumptions.assumeTrue(Files.isRegularFile(generator), "certificate generator not present in this checkout");
        Assumptions.assumeTrue(new ProcessBuilder("sh", "-c",
                "command -v openssl >/dev/null && command -v keytool >/dev/null")
                .start().waitFor() == 0, "OpenSSL and JDK keytool are needed");
        Path out = temp.resolve("certificates");
        ProcessBuilder process = new ProcessBuilder("bash", generator.toString(), out.toString(),
                "127.0.0.1", "east", "west");
        process.redirectErrorStream(true);
        Process created = process.start();
        String output = new String(created.getInputStream().readAllBytes());
        assertEquals(0, created.waitFor(), output);
        return out;
    }

    @Test
    void mutuallyAuthenticatedTls13ChecksShardAndGatewaySpiffeIdentity() throws Exception {
        Path dir = createEphemeralCerts();
        String password = Files.readString(dir.resolve("store-password.txt")).strip();
        SSLContext gateway = sslContext(dir.resolve("gateway.p12"), dir.resolve("truststore.p12"), password);
        SSLContext east = sslContext(dir.resolve("shard-east.p12"), dir.resolve("truststore.p12"), password);

        try (SSLServerSocket listener = (SSLServerSocket) gateway.getServerSocketFactory()
                .createServerSocket(0)) {
            listener.setEnabledProtocols(new String[]{"TLSv1.3"});
            listener.setNeedClientAuth(true);
            CompletableFuture<Void> accepted = CompletableFuture.runAsync(() -> {
                try (SSLSocket peer = (SSLSocket) listener.accept()) {
                    peer.setSoTimeout(5000);
                    peer.setEnabledProtocols(new String[]{"TLSv1.3"});
                    peer.startHandshake();
                    assertEquals("TLSv1.3", peer.getSession().getProtocol());
                    MeshTls.requireShard(peer, "east");
                    assertEquals("east", MeshTls.shardId(peer));
                    assertThrows(java.io.IOException.class, () -> MeshTls.requireShard(peer, "west"));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            try (SSLSocket client = (SSLSocket) east.getSocketFactory()
                    .createSocket("127.0.0.1", listener.getLocalPort())) {
                client.setEnabledProtocols(new String[]{"TLSv1.3"});
                client.setSoTimeout(5000);
                SSLParameters params = client.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                client.setSSLParameters(params);
                client.startHandshake();
                MeshTls.requireGateway(client);
                assertEquals("TLSv1.3", client.getSession().getProtocol());
            }
            accepted.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void plaintextCannotMasqueradeAsAuthenticatedMeshPeer() throws Exception {
        try (java.net.ServerSocket listener = new java.net.ServerSocket(0);
             Socket client = new Socket("127.0.0.1", listener.getLocalPort());
             Socket accepted = listener.accept()) {
            assertThrows(java.io.IOException.class, () -> MeshTls.requireShard(accepted, "east"));
            assertThrows(java.io.IOException.class, () -> MeshTls.requireGateway(client));
        }
    }
}
