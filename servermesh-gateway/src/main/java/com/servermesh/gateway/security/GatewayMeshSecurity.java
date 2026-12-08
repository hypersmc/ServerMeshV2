package com.servermesh.gateway.security;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.security.MeshCertificateTools;
import com.servermesh.common.security.MeshEnrollmentProtocol;
import com.servermesh.common.security.MeshTls;
import org.bouncycastle.pkcs.PKCS10CertificationRequest;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Self-managed per-installation mesh CA and authorized shard enrollments.
 * Operates entirely within Gateway's writable game/container directory.
 *
 * The one-time operator action is to copy a per-shard enrollment token to
 * that Paper adapter's config.yml. No host root, Docker volume mounts,
 * openssl, keytool, extra exposed ports, or environment variables are needed.
 */
public final class GatewayMeshSecurity {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Path directory;
    private final Map<String, String> tokens = new LinkedHashMap<>();
    private final Map<String, String> issuedFingerprints = new LinkedHashMap<>();
    private final Set<String> allowedShards;
    private final String storePassword;
    private final KeyStore rootStore;
    private final X509Certificate ca;
    private final PrivateKey caKey;
    private final SSLContext ssl;

    public GatewayMeshSecurity(Path configDirectory, List<ShardRoute> routes) throws Exception {
        this.directory = configDirectory.resolve(".servermesh").resolve("security").toAbsolutePath().normalize();
        Files.createDirectories(directory);
        if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        }
        List<String> ids = routes.stream().map(ShardRoute::shardId).toList();
        if (ids.stream().anyMatch(id -> id == null || !id.matches("[A-Za-z0-9_-]{1,128}"))
                || Set.copyOf(ids).size() != ids.size()) {
            throw new IOException("Gateway routes must have unique valid shardIds before mTLS enrollment");
        }
        allowedShards = Set.copyOf(ids);
        Path passFile = directory.resolve("store-password");
        Path rootFile = directory.resolve("ca-identity.p12");
        Path gatewayFile = directory.resolve("gateway-identity.p12");
        Path trustFile = directory.resolve("truststore.p12");
        boolean started = Files.exists(passFile, LinkOption.NOFOLLOW_LINKS)
                || Files.exists(rootFile, LinkOption.NOFOLLOW_LINKS)
                || Files.exists(gatewayFile, LinkOption.NOFOLLOW_LINKS)
                || Files.exists(trustFile, LinkOption.NOFOLLOW_LINKS);
        if (started && (!Files.isRegularFile(passFile, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(rootFile, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(gatewayFile, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(trustFile, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("partial Gateway CA state detected at " + directory
                    + "; restore backup; refusing to recreate or silently rotate root CA");
        }

        if (!started) {
            storePassword = MeshCertificateTools.randomToken();
            KeyPair rootKeys = MeshCertificateTools.keyPair();
            X509Certificate generatedCa = MeshCertificateTools.createCa(rootKeys);
            KeyStore caStore = KeyStore.getInstance("PKCS12");
            caStore.load(null, storePassword.toCharArray());
            caStore.setKeyEntry("ca", rootKeys.getPrivate(), storePassword.toCharArray(),
                    new java.security.cert.Certificate[]{generatedCa});
            KeyStore gateway = issueGatewayIdentity(generatedCa, rootKeys.getPrivate());
            KeyStore trust = MeshCertificateTools.trust(generatedCa, storePassword);
            writePrivate(passFile, storePassword.getBytes(StandardCharsets.US_ASCII));
            MeshCertificateTools.save(rootFile, caStore, storePassword);
            MeshCertificateTools.save(gatewayFile, gateway, storePassword);
            MeshCertificateTools.save(trustFile, trust, storePassword);
            System.out.printf("[gateway] created local mesh CA in %s (CA private key NEVER leaves Gateway)%n",
                    directory);
        } else {
            storePassword = Files.readString(passFile, StandardCharsets.US_ASCII).strip();
        }
        rootStore = MeshCertificateTools.load(rootFile, storePassword);
        ca = (X509Certificate) rootStore.getCertificate("ca");
        caKey = (PrivateKey) rootStore.getKey("ca", storePassword.toCharArray());
        if (ca == null || caKey == null) throw new IOException("CA identity missing: restore Gateway security backup");
        ca.checkValidity();
        ca.verify(ca.getPublicKey());

        KeyStore gatewayIdentity = MeshCertificateTools.load(gatewayFile, storePassword);
        X509Certificate gatewayCert = (X509Certificate) gatewayIdentity.getCertificate("identity");
        if (gatewayCert == null) throw new IOException("Gateway identity missing");
        gatewayCert.verify(ca.getPublicKey());
        if (MeshCertificateTools.nearExpiry(gatewayCert)) {
            gatewayIdentity = issueGatewayIdentity(ca, caKey);
            MeshCertificateTools.save(gatewayFile, gatewayIdentity, storePassword);
            System.out.println("[gateway] renewed local Gateway mTLS leaf certificate");
        }
        ssl = MeshCertificateTools.ssl(gatewayIdentity,
                MeshCertificateTools.load(trustFile, storePassword), storePassword);
        reconcile();
    }

    private KeyStore issueGatewayIdentity(X509Certificate root, PrivateKey rootKey) throws Exception {
        KeyPair keys = MeshCertificateTools.keyPair();
        return MeshCertificateTools.identity(keys,
                MeshCertificateTools.issueGateway(keys, root, rootKey), root, storePassword);
    }

    public SSLContext context() { return ssl; }

    public Path directory() { return directory; }

    /** Reconcile exactly the configured routes on each Gateway start. */
    private synchronized void reconcile() throws Exception {
        Path tokenFile = directory.resolve("enrollment-tokens.json");
        if (Files.exists(tokenFile, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(tokenFile, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("unsafe enrollment token file");
            }
            Map<String, String> stored = MAPPER.readValue(tokenFile.toFile(), new TypeReference<>() {});
            for (var entry : stored.entrySet()) {
                if (allowedShards.contains(entry.getKey())) {
                    MeshEnrollmentProtocol.validateToken(entry.getValue());
                    tokens.put(entry.getKey(), entry.getValue());
                }
            }
        }
        int created = 0;
        for (String id : allowedShards.stream().sorted().toList()) {
            if (!tokens.containsKey(id)) {
                tokens.put(id, MeshCertificateTools.randomToken());
                created++;
            }
        }
        writePrivate(tokenFile, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(tokens));
        Path issuedFile = directory.resolve("issued-certs.json");
        if (Files.exists(issuedFile, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(issuedFile, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("unsafe issued-certs state");
            }
            Map<String, String> stored = MAPPER.readValue(issuedFile.toFile(), new TypeReference<>() {});
            for (var entry : stored.entrySet()) {
                if (allowedShards.contains(entry.getKey())) {
                    issuedFingerprints.put(entry.getKey(), entry.getValue());
                }
            }
        }
        saveIssued();
        System.out.printf("[gateway] mesh PKI ready: %d allowed shards, %d new enrollments; "
                        + "copy each shard token from %s to its Paper config.yml%n",
                allowedShards.size(), created, tokenFile);
    }

    public synchronized String tokenFor(String shardId) {
        return tokens.get(shardId);
    }

    /** Only Gateway holds the CA signing key. Issued identities are proof-of-possession CSRs. */
    public synchronized MeshEnrollmentProtocol.CertificateBundle issue(String shardId, byte[] csr)
            throws Exception {
        if (!allowedShards.contains(shardId)) throw new IOException("shard removed from Gateway routes");
        X509Certificate leaf = MeshCertificateTools.issueShard(
                new PKCS10CertificationRequest(csr), ca, caKey, shardId);
        issuedFingerprints.put(shardId, MeshCertificateTools.fingerprint(leaf));
        saveIssued(); // certificate is not delivered unless the authorization record is durable
        System.out.printf("[gateway] issued/rotated mTLS client certificate for shard=%s%n", shardId);
        return new MeshEnrollmentProtocol.CertificateBundle(leaf.getEncoded(), ca.getEncoded());
    }

    /** No cert may claim a route that was removed or one of its older rotated identities. */
    public synchronized void requireAuthorized(Socket socket, String shardId) throws IOException {
        MeshTls.requireShard(socket, shardId);
        if (!allowedShards.contains(shardId)) throw new IOException("unconfigured shard rejected");
        try {
            X509Certificate peer = (X509Certificate)
                    ((javax.net.ssl.SSLSocket) socket).getSession().getPeerCertificates()[0];
            if (!MeshCertificateTools.fingerprint(peer).equals(issuedFingerprints.get(shardId))) {
                throw new IOException("shard certificate not issued by current Gateway enrollment state");
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("cannot authorize shard mTLS identity", e);
        }
    }

    private synchronized void saveIssued() throws Exception {
        writePrivate(directory.resolve("issued-certs.json"),
                MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(issuedFingerprints));
    }

    private static void writePrivate(Path path, byte[] value) throws Exception {
        Path temp = Files.createTempFile(path.getParent(), ".mesh-private-", ".tmp");
        try {
            MeshCertificateTools.restrict(temp);
            Files.write(temp, value);
            Files.move(temp, path, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
