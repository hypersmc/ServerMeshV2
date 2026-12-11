package com.servermesh.common.security;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequest;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder;
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/** Certificate plumbing for unprivileged Pterodactyl/Docker runtimes (no keytool/openssl). */
public final class MeshCertificateTools {
    public static final String GATEWAY_URI = "spiffe://servermesh/gateway";
    public static final String SHARD_PREFIX = "spiffe://servermesh/shard/";
    private static final SecureRandom RANDOM = new SecureRandom();

    private MeshCertificateTools() {}

    public static KeyPair keyPair() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(3072, RANDOM);
        return generator.generateKeyPair();
    }

    private static ContentSigner signer(PrivateKey key) throws Exception {
        return new JcaContentSignerBuilder("SHA256withRSA").build(key);
    }

    private static X509Certificate finish(X509v3CertificateBuilder builder, PrivateKey key)
            throws Exception {
        X509CertificateHolder holder = builder.build(signer(key));
        return new JcaX509CertificateConverter().getCertificate(holder);
    }

    public static X509Certificate createCa(KeyPair key) throws Exception {
        Instant now = Instant.now();
        X500Name subject = new X500Name("CN=ServerMesh Private CA");
        X509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                subject, serial(), java.util.Date.from(now.minus(1, ChronoUnit.DAYS)),
                java.util.Date.from(now.plus(3650, ChronoUnit.DAYS)),
                subject, key.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
        builder.addExtension(Extension.keyUsage, true,
                new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
        X509Certificate certificate = finish(builder, key.getPrivate());
        certificate.verify(key.getPublic());
        return certificate;
    }

    public static X509Certificate issueGateway(KeyPair key, X509Certificate ca, PrivateKey caKey)
            throws Exception {
        return issue(key.getPublic(), ca, caKey, GATEWAY_URI, true);
    }

    public static X509Certificate issueShard(PKCS10CertificationRequest csr, X509Certificate ca,
                                              PrivateKey caKey, String shardId) throws Exception {
        validateShard(shardId);
        JcaPKCS10CertificationRequest request = new JcaPKCS10CertificationRequest(csr);
        PublicKey publicKey = request.getPublicKey();
        if (!csr.isSignatureValid(new JcaContentVerifierProviderBuilder().build(publicKey))) {
            throw new GeneralSecurityException("invalid enrollment CSR signature");
        }
        // Never allow client-supplied SAN, CA extensions, or serverAuth privileges.
        return issue(publicKey, ca, caKey, SHARD_PREFIX + shardId, false);
    }

    private static X509Certificate issue(PublicKey publicKey, X509Certificate ca,
                                         PrivateKey caKey, String uri, boolean gateway)
            throws Exception {
        Instant now = Instant.now();
        X509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                ca, serial(), java.util.Date.from(now.minus(1, ChronoUnit.DAYS)),
                java.util.Date.from(now.plus(180, ChronoUnit.DAYS)),
                new X500Name("CN=" + (gateway ? "ServerMesh-Gateway" : "ServerMesh-Shard")),
                publicKey);
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
        builder.addExtension(Extension.keyUsage, true,
                new KeyUsage(KeyUsage.digitalSignature | KeyUsage.keyEncipherment));
        builder.addExtension(Extension.extendedKeyUsage, false,
                new ExtendedKeyUsage(gateway ? KeyPurposeId.id_kp_serverAuth : KeyPurposeId.id_kp_clientAuth));
        builder.addExtension(Extension.subjectAlternativeName, false,
                new GeneralNames(new GeneralName(GeneralName.uniformResourceIdentifier, uri)));
        X509Certificate certificate = finish(builder, caKey);
        certificate.verify(ca.getPublicKey());
        return certificate;
    }

    public static byte[] csr(KeyPair key, String shardId) throws Exception {
        validateShard(shardId);
        var builder = new JcaPKCS10CertificationRequestBuilder(
                new X500Name("CN=ServerMesh-Client"), key.getPublic());
        return builder.build(signer(key.getPrivate())).getEncoded();
    }

    public static void validateShard(String shardId) {
        if (shardId == null || !shardId.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("invalid shard identifier");
        }
    }

    public static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static String fingerprint(X509Certificate certificate) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(certificate.getEncoded()));
    }

    public static boolean nearExpiry(X509Certificate certificate) {
        return certificate.getNotAfter().toInstant()
                .isBefore(Instant.now().plus(30, ChronoUnit.DAYS));
    }

    public static void checkIssued(X509Certificate issued, X509Certificate ca, KeyPair key,
                                   String shardId) throws Exception {
        issued.verify(ca.getPublicKey());
        ca.verify(ca.getPublicKey());
        issued.checkValidity();
        ca.checkValidity();
        if (!Arrays.equals(issued.getPublicKey().getEncoded(), key.getPublic().getEncoded())) {
            throw new GeneralSecurityException("certificate does not match generated private key");
        }
        if (!hasUri(issued, SHARD_PREFIX + shardId)) {
            throw new GeneralSecurityException("wrong signed shard identity");
        }
        List<String> eku = issued.getExtendedKeyUsage();
        if (eku == null || !eku.contains(KeyPurposeId.id_kp_clientAuth.getId())) {
            throw new GeneralSecurityException("certificate lacks TLS client authentication");
        }
    }

    public static boolean hasUri(X509Certificate cert, String identity) throws Exception {
        var sans = cert.getSubjectAlternativeNames();
        if (sans == null) return false;
        int n = 0;
        for (var entry : sans) {
            if (entry.size() >= 2 && Integer.valueOf(6).equals(entry.get(0))) {
                if (identity.equals(entry.get(1))) n++;
                else if (String.valueOf(entry.get(1)).startsWith("spiffe://servermesh/")) {
                    throw new GeneralSecurityException("multiple/mismatched mesh URI identities");
                }
            }
        }
        return n == 1;
    }

    public static KeyStore identity(KeyPair key, X509Certificate cert, X509Certificate ca,
                                    String password) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, password.toCharArray());
        store.setKeyEntry("identity", key.getPrivate(), password.toCharArray(),
                new java.security.cert.Certificate[]{cert, ca});
        return store;
    }

    public static KeyStore trust(X509Certificate ca, String password) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, password.toCharArray());
        store.setCertificateEntry("mesh-ca", ca);
        return store;
    }

    public static KeyStore load(Path file, String password) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(file)) {
            store.load(input, password.toCharArray());
        }
        return store;
    }

    public static void save(Path file, KeyStore store, String password) throws Exception {
        Path tmp = Files.createTempFile(file.getParent(), ".mesh-", ".tmp");
        try {
            restrict(tmp);
            try (OutputStream output = Files.newOutputStream(tmp)) {
                store.store(output, password.toCharArray());
            }
            Files.move(tmp, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public static void restrict(Path file) throws IOException {
        if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        }
    }

    public static SSLContext ssl(KeyStore identity, KeyStore trust, String password)
            throws Exception {
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(identity, password.toCharArray());
        TrustManagerFactory trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trusted.init(trust);
        SSLContext ssl = SSLContext.getInstance("TLSv1.3");
        ssl.init(keys.getKeyManagers(), trusted.getTrustManagers(), RANDOM);
        return ssl;
    }

    private static BigInteger serial() {
        return new BigInteger(160, RANDOM).abs().add(BigInteger.ONE);
    }
}
