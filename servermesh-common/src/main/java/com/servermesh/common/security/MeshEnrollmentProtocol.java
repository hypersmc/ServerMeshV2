package com.servermesh.common.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509TrustManager;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.HexFormat;

/**
 * One-shot, pre-mTLS enrollment on the SAME TLS 1.3 private mesh port.
 *
 * The initial TLS connection cannot yet validate the private CA. Instead, the
 * gateway must prove possession of a strong 256-bit per-shard enrollment token
 * bound to the TLS session's actual peer certificate, CSR and two fresh nonces.
 * A transparent TLS MITM cannot replay that proof for its own certificate.
 * No private key ever leaves the shard. All ordinary mesh operations still
 * require a valid mTLS client certificate.
 */
public final class MeshEnrollmentProtocol {
    public static final int MAGIC = 0x534D454E; // SMEN, different from SMBC and SMBP
    public static final int VERSION = 1;
    private static final int NONCE_SIZE = 32;
    private static final int MAX_CSR = 8192;
    private static final int MAX_CERT = 16384;
    private static final SecureRandom RANDOM = new SecureRandom();

    @FunctionalInterface
    public interface Issuer {
        CertificateBundle issue(String shardId, byte[] csr) throws Exception;
    }
    public record CertificateBundle(byte[] issuedCertificate, byte[] caCertificate) {}
    public record Issued(X509Certificate certificate, X509Certificate ca) {}

    private MeshEnrollmentProtocol() {}

    public static void validateToken(String token) {
        if (token == null || !token.matches("[a-fA-F0-9]{64}")) {
            throw new IllegalArgumentException("enrollment requires a 32-byte random hexadecimal per-shard token");
        }
    }

    /** Called with four bytes of MAGIC already consumed by Gateway. */
    public static String serve(SSLSocket ssl, java.util.function.Function<String, String> tokenLookup,
                               Issuer issuer) throws Exception {
        DataInputStream input = new DataInputStream(ssl.getInputStream());
        DataOutputStream output = new DataOutputStream(ssl.getOutputStream());
        if (input.readUnsignedByte() != VERSION) throw new IOException("unsupported enrollment version");
        String shard = input.readUTF();
        MeshCertificateTools.validateShard(shard);
        String token = tokenLookup.apply(shard);
        if (token == null) throw new IOException("unknown or removed shard cannot enroll");
        validateToken(token);
        byte[] nonce = new byte[NONCE_SIZE];
        input.readFully(nonce);
        int csrSize = input.readInt();
        if (csrSize <= 0 || csrSize > MAX_CSR) throw new IOException("invalid enrollment CSR length");
        byte[] csr = new byte[csrSize];
        input.readFully(csr);
        byte[] gatewayNonce = random();
        byte[] serverCert = ssl.getSession().getLocalCertificates()[0].getEncoded();
        output.write(gatewayNonce);
        output.write(mac(token, "server", shard, nonce, gatewayNonce, serverCert, csr));
        output.flush();
        byte[] clientProof = new byte[32];
        input.readFully(clientProof);
        if (!MessageDigest.isEqual(clientProof,
                mac(token, "client", shard, nonce, gatewayNonce, serverCert, csr))) {
            throw new IOException("enrollment authentication failed for " + shard);
        }
        // Only AFTER both proofs may the gateway issue a signed client cert.
        CertificateBundle signed = issuer.issue(shard, csr);
        if (signed.issuedCertificate().length < 1 || signed.issuedCertificate().length > MAX_CERT
                || signed.caCertificate().length < 1 || signed.caCertificate().length > MAX_CERT) {
            throw new IOException("invalid issued certificate size");
        }
        output.writeInt(signed.issuedCertificate().length);
        output.write(signed.issuedCertificate());
        output.writeInt(signed.caCertificate().length);
        output.write(signed.caCertificate());
        output.flush();
        return shard;
    }

    public static Issued enroll(String host, int port, String shardId, String token,
                                KeyPair privateIdentity, X509Certificate previouslyPinnedCa)
            throws Exception {
        validateToken(token);
        MeshCertificateTools.validateShard(shardId);
        byte[] csr = MeshCertificateTools.csr(privateIdentity, shardId);
        byte[] nonce = random();

        // Enrollment only. A trust-all socket must NEVER be used for normal mesh
        // messages, and the server is authenticated by the MAC *before* accepting
        // any certificate returned on this channel.
        SSLContext temporary = SSLContext.getInstance("TLSv1.3");
        temporary.init(null, new javax.net.ssl.TrustManager[]{new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }}, RANDOM);
        Socket underlying = new Socket();
        try {
            underlying.connect(new InetSocketAddress(host, port), 5000);
            try (SSLSocket ssl = (SSLSocket) temporary.getSocketFactory()
                    .createSocket(underlying, host, port, true)) {
                ssl.setEnabledProtocols(new String[]{"TLSv1.3"});
                ssl.setSoTimeout(8000);
                ssl.startHandshake();
                X509Certificate gatewayCert =
                        (X509Certificate) ssl.getSession().getPeerCertificates()[0];
                if (!MeshCertificateTools.hasUri(gatewayCert, MeshCertificateTools.GATEWAY_URI)) {
                    throw new IOException("enrollment peer has no Gateway role certificate");
                }
                DataOutputStream output = new DataOutputStream(ssl.getOutputStream());
                DataInputStream input = new DataInputStream(ssl.getInputStream());
                output.writeInt(MAGIC);
                output.writeByte(VERSION);
                output.writeUTF(shardId);
                output.write(nonce);
                output.writeInt(csr.length);
                output.write(csr);
                output.flush();
                byte[] gatewayNonce = new byte[NONCE_SIZE];
                input.readFully(gatewayNonce);
                byte[] proof = new byte[32];
                input.readFully(proof);
                byte[] gatewayDer = gatewayCert.getEncoded();
                if (!MessageDigest.isEqual(proof,
                        mac(token, "server", shardId, nonce, gatewayNonce, gatewayDer, csr))) {
                    throw new IOException("Gateway enrollment server proof failed: TLS peer not authenticated");
                }
                output.write(mac(token, "client", shardId, nonce, gatewayNonce, gatewayDer, csr));
                output.flush();
                byte[] issuedDer = readBounded(input, "client certificate");
                byte[] caDer = readBounded(input, "CA certificate");
                var factory = java.security.cert.CertificateFactory.getInstance("X.509");
                X509Certificate issued = (X509Certificate) factory.generateCertificate(
                        new java.io.ByteArrayInputStream(issuedDer));
                X509Certificate ca = (X509Certificate) factory.generateCertificate(
                        new java.io.ByteArrayInputStream(caDer));
                MeshCertificateTools.checkIssued(issued, ca, privateIdentity, shardId);
                gatewayCert.verify(ca.getPublicKey());
                if (previouslyPinnedCa != null && !MessageDigest.isEqual(
                        ca.getEncoded(), previouslyPinnedCa.getEncoded())) {
                    throw new IOException("Gateway root CA changed unexpectedly; manual trust reset required");
                }
                return new Issued(issued, ca);
            }
        } finally {
            try { underlying.close(); } catch (IOException ignored) {}
        }
    }

    private static byte[] readBounded(DataInputStream input, String description) throws IOException {
        int n = input.readInt();
        if (n <= 0 || n > MAX_CERT) throw new IOException("invalid " + description + " size " + n);
        byte[] bytes = new byte[n];
        input.readFully(bytes);
        return bytes;
    }

    private static byte[] random() {
        byte[] nonce = new byte[NONCE_SIZE];
        RANDOM.nextBytes(nonce);
        return nonce;
    }

    private static byte[] mac(String token, String direction, String shard,
                              byte[] a, byte[] b, byte[] serverCertificate, byte[] csr)
            throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(HexFormat.of().parseHex(token), "HmacSHA256"));
        mac.update("ServerMesh-enroll-v1".getBytes(StandardCharsets.US_ASCII));
        mac.update((byte) 0);
        mac.update(direction.getBytes(StandardCharsets.US_ASCII));
        mac.update((byte) 0);
        mac.update(shard.getBytes(StandardCharsets.UTF_8));
        mac.update((byte) 0);
        mac.update(a);
        mac.update(b);
        mac.update(MessageDigest.getInstance("SHA-256").digest(serverCertificate));
        mac.update(MessageDigest.getInstance("SHA-256").digest(csr));
        return mac.doFinal();
    }
}
