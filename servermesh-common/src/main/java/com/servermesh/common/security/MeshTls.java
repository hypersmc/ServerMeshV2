package com.servermesh.common.security;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Objects;

/**
 * Mandatory TLS 1.3 mutually authenticated mesh transport.
 *
 * Uses either an operator-supplied PKCS12 identity/trust environment or an
 * auto-enrolled private CA identity stored in the container's writable volume.
 * Manual identities verify DNS/IP SAN; generated identities verify the pinned
 * CA and exact ServerMesh SPIFFE URI role. Application traffic stays mTLS.
 */
public final class MeshTls {
    private static volatile SSLContext context;
    private static volatile boolean autoMode;
    private static volatile boolean enrollmentListener;

    /** Install a persistent, pure-Java local identity before any mesh connections. */
    public static synchronized void installAuto(SSLContext generated, boolean gatewayMayEnroll) {
        context = Objects.requireNonNull(generated, "generated TLS context");
        autoMode = true;
        enrollmentListener = gatewayMayEnroll;
    }

    /** Explicit external PKCS12 environments retain legacy strict DNS/IP SAN validation. */
    public static boolean manualEnvironmentPresent() {
        return System.getenv("SERVERMESH_TLS_KEYSTORE") != null
                && !System.getenv("SERVERMESH_TLS_KEYSTORE").isBlank();
    }
    private static final String SHARD_PREFIX = "spiffe://servermesh/shard/";
    private static final String GATEWAY_URI = "spiffe://servermesh/gateway";

    private MeshTls() {}

    public static SSLContext context() throws IOException {
        SSLContext cached = context;
        if (cached != null) return cached;
        synchronized (MeshTls.class) {
            if (context == null) context = createFromEnvironment();
            return context;
        }
    }

    private static SSLContext createFromEnvironment() throws IOException {
        try {
            String keyPath = required("SERVERMESH_TLS_KEYSTORE");
            String keyPassword = required("SERVERMESH_TLS_KEYSTORE_PASSWORD");
            String trustPath = required("SERVERMESH_TLS_TRUSTSTORE");
            String trustPassword = required("SERVERMESH_TLS_TRUSTSTORE_PASSWORD");
            KeyStore identity = KeyStore.getInstance("PKCS12");
            try (InputStream input = Files.newInputStream(Path.of(keyPath))) {
                identity.load(input, keyPassword.toCharArray());
            }
            KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(identity, keyPassword.toCharArray());
            KeyStore trust = KeyStore.getInstance("PKCS12");
            try (InputStream input = Files.newInputStream(Path.of(trustPath))) {
                trust.load(input, trustPassword.toCharArray());
            }
            TrustManagerFactory trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trusted.init(trust);
            SSLContext tls = SSLContext.getInstance("TLSv1.3");
            tls.init(keys.getKeyManagers(), trusted.getTrustManagers(), new SecureRandom());
            return tls;
        } catch (Exception e) {
            throw new IOException("mTLS configuration invalid; provide SERVERMESH_TLS_KEYSTORE, "
                    + "SERVERMESH_TLS_KEYSTORE_PASSWORD, SERVERMESH_TLS_TRUSTSTORE and "
                    + "SERVERMESH_TLS_TRUSTSTORE_PASSWORD", e);
        }
    }

    public static SSLServerSocket listen(String host, int port) throws IOException {
        SSLServerSocketFactory factory = context().getServerSocketFactory();
        SSLServerSocket server = (SSLServerSocket) factory.createServerSocket(
                port, 128, java.net.InetAddress.getByName(host));
        server.setEnabledProtocols(new String[]{"TLSv1.3"});
        // Enrollment is restricted to a dedicated authenticated SMEN frame
        // inside TLS; all normal mesh frames still require a client certificate.
        if (enrollmentListener) server.setWantClientAuth(true);
        else server.setNeedClientAuth(true);
        return server;
    }

    public static SSLSocket connect(String host, int port) throws IOException {
        SSLSocketFactory factory = context().getSocketFactory();
        // Keep the exact configured DNS/IP host as the TLS peer name, while
        // still enforcing a finite underlying TCP connect timeout.
        Socket underlying = new Socket();
        try {
            underlying.connect(new InetSocketAddress(host, port), 3000);
        } catch (IOException e) {
            try { underlying.close(); } catch (IOException ignored) {}
            throw e;
        }
        SSLSocket socket = null;
        try {
            socket = (SSLSocket) factory.createSocket(underlying, host, port, true);
            socket.setSoTimeout(5000);
            socket.setEnabledProtocols(new String[]{"TLSv1.3"});
            SSLParameters params = socket.getSSLParameters();
            // Automatic private-CA mode pins the private root and SPIFFE
            // Gateway role; DNS/IP on dynamic container-host addresses is not
            // an identity boundary. Manual external certificates retain HTTPS
            // endpoint verification for compatibility.
            if (!autoMode) params.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(params);
            socket.startHandshake();
            requireGateway(socket);
            return socket;
        } catch (Exception e) {
            try { if (socket != null) socket.close(); } catch (IOException ignored) {}
            try { underlying.close(); } catch (IOException ignored) {}
            throw e instanceof IOException io ? io : new IOException("Gateway mTLS handshake failed", e);
        }
    }

    public static void requireGateway(Socket socket) throws IOException {
        if (!GATEWAY_URI.equals(uriIdentity(socket))) {
            throw new IOException("Gateway certificate missing expected SPIFFE URI SAN");
        }
    }

    public static void requireShard(Socket socket, String shardId) throws IOException {
        if (shardId == null || shardId.isBlank()
                || !Objects.equals(SHARD_PREFIX + shardId, uriIdentity(socket))) {
            throw new IOException("mTLS peer certificate shard identity mismatch: " + shardId);
        }
    }

    /** Return a single well-defined identity, never an arbitrary first matching SAN. */
    public static String shardId(Socket socket) throws IOException {
        String identity = uriIdentity(socket);
        if (!identity.startsWith(SHARD_PREFIX)) throw new IOException("expected a shard client certificate");
        String shard = identity.substring(SHARD_PREFIX.length());
        if (!shard.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IOException("invalid shard identity in client certificate");
        }
        return shard;
    }

    private static String uriIdentity(Socket socket) throws IOException {
        if (!(socket instanceof SSLSocket ssl)) {
            throw new IOException("plaintext internal mesh connection refused (mTLS required)");
        }
        try {
            Certificate[] chain = ssl.getSession().getPeerCertificates();
            if (chain.length < 1 || !(chain[0] instanceof X509Certificate cert)) {
                throw new IOException("peer did not present an X.509 certificate");
            }
            Collection<java.util.List<?>> names = cert.getSubjectAlternativeNames();
            String identity = null;
            if (names != null) for (java.util.List<?> name : names) {
                if (name.size() >= 2 && Integer.valueOf(6).equals(name.get(0))) {
                    String value = String.valueOf(name.get(1));
                    if (value.startsWith(SHARD_PREFIX) || GATEWAY_URI.equals(value)) {
                        if (identity != null) throw new IOException("ambiguous multiple mesh identity SANs");
                        identity = value;
                    }
                }
            }
            if (identity == null) throw new IOException("no valid ServerMesh SPIFFE URI SAN on certificate");
            return identity;
        } catch (javax.net.ssl.SSLPeerUnverifiedException | CertificateParsingException e) {
            throw new IOException("peer mTLS certificate verification failed", e);
        }
    }

    private static String required(String key) throws IOException {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IOException("missing environment variable " + key);
        return value;
    }
}
