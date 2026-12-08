package com.servermesh.common.security;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;

/**
 * Paper or Bootstrap may enroll from the same plugin-writable folder.
 * Private keys are generated locally; the Gateway signs only a CSR.
 * No global Pterodactyl environment variable, host shell or root is needed.
 */
public final class MeshAutoNodeSecurity {
    private MeshAutoNodeSecurity() {}

    public static SSLContext prepare(Path pluginData, String gatewayHost, int gatewayPort,
                                     String shardId, String token) throws Exception {
        MeshCertificateTools.validateShard(shardId);
        Path dir = pluginData.toAbsolutePath().normalize().resolve("mesh-security");
        Files.createDirectories(dir);
        if (Files.getFileStore(dir).supportsFileAttributeView("posix")) {
            Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
        }
        Path passwordFile = dir.resolve("store-password");
        Path identityFile = dir.resolve("identity.p12");
        Path trustFile = dir.resolve("truststore.p12");
        Path tokenMarker = dir.resolve("enrollment-token.sha256");
        String currentTokenHash = "";
        if (token != null && !token.isBlank()) {
            MeshEnrollmentProtocol.validateToken(token);
            currentTokenHash = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(token.getBytes(StandardCharsets.US_ASCII)));
        }
        String previousTokenHash = Files.isRegularFile(tokenMarker, LinkOption.NOFOLLOW_LINKS)
                ? Files.readString(tokenMarker, StandardCharsets.US_ASCII).strip() : "";
        boolean started = Files.exists(passwordFile, LinkOption.NOFOLLOW_LINKS)
                || Files.exists(identityFile, LinkOption.NOFOLLOW_LINKS)
                || Files.exists(trustFile, LinkOption.NOFOLLOW_LINKS);
        if (started && (!Files.isRegularFile(passwordFile, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(identityFile, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(trustFile, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("incomplete shard mTLS state: " + dir
                    + "; restore existing files or move them aside together after review");
        }
        String password = started ? Files.readString(passwordFile, StandardCharsets.US_ASCII).strip()
                : MeshCertificateTools.randomToken();
        KeyStore identity = null;
        KeyStore trust = null;
        X509Certificate priorCa = null;
        boolean renew = !started;
        if (started) {
            identity = MeshCertificateTools.load(identityFile, password);
            trust = MeshCertificateTools.load(trustFile, password);
            X509Certificate issued = (X509Certificate) identity.getCertificate("identity");
            priorCa = (X509Certificate) trust.getCertificate("mesh-ca");
            if (priorCa == null || issued == null
                    || identity.getKey("identity", password.toCharArray()) == null) {
                throw new IOException("existing shard certificate/trust/key missing: " + dir);
            }
            issued.verify(priorCa.getPublicKey());
            if (!MeshCertificateTools.hasUri(issued, MeshCertificateTools.SHARD_PREFIX + shardId)) {
                throw new IOException("stored shard certificate belongs to a DIFFERENT shard; not reusing");
            }
            if (MeshCertificateTools.nearExpiry(priorCa)) {
                throw new IOException("Gateway CA expires soon; coordinated CA rotation required");
            }
            // If a shard was removed and later re-added, Gateway generates a
            // NEW enrollment token. Detect it here and rotate the old key
            // immediately rather than retrying a revoked valid-looking cert.
            renew = MeshCertificateTools.nearExpiry(issued)
                    || (!currentTokenHash.isEmpty()
                        && !currentTokenHash.equals(previousTokenHash));
        }
        if (renew) {
            MeshEnrollmentProtocol.validateToken(token);
            KeyPair keys = MeshCertificateTools.keyPair();
            MeshEnrollmentProtocol.Issued issued = MeshEnrollmentProtocol.enroll(
                    gatewayHost, gatewayPort, shardId, token, keys, priorCa);
            identity = MeshCertificateTools.identity(keys, issued.certificate(),
                    issued.ca(), password);
            trust = MeshCertificateTools.trust(issued.ca(), password);
            if (!started) writePrivate(passwordFile, password.getBytes(StandardCharsets.US_ASCII));
            MeshCertificateTools.save(identityFile, identity, password);
            MeshCertificateTools.save(trustFile, trust, password);
            Path tmpHash = Files.createTempFile(dir, ".mesh-token-", ".tmp");
            try {
                MeshCertificateTools.restrict(tmpHash);
                Files.writeString(tmpHash, currentTokenHash, StandardCharsets.US_ASCII);
                Files.move(tmpHash, tokenMarker,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmpHash);
            }
            System.out.printf("[servermesh] shard=%s %s local mTLS identity in %s%n",
                    shardId, started ? "renewed" : "enrolled", dir);
        }
        return MeshCertificateTools.ssl(identity, trust, password);
    }

    private static void writePrivate(Path path, byte[] bytes) throws Exception {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("refusing overwrite of existing private state " + path);
        }
        Path tmp = Files.createTempFile(path.getParent(), ".mesh-", ".tmp");
        try {
            MeshCertificateTools.restrict(tmp);
            Files.write(tmp, bytes);
            Files.move(tmp, path, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * Bootstrap has no Bukkit YAML dependency; read one scalar from the
     * existing plugin's meshSecurity section and reject ambiguous duplicates.
     */
    public static String enrollmentTokenFromPaperYaml(Path pluginConfig) throws IOException {
        boolean inside = false;
        String token = null;
        for (String line : Files.readAllLines(pluginConfig, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            if (!Character.isWhitespace(line.charAt(0))) {
                inside = line.strip().equals("meshSecurity:");
                continue;
            }
            if (!inside) continue;
            var matcher = java.util.regex.Pattern.compile(
                    "^\\s+enrollmentToken\\s*:\\s*([^#]*)(?:#.*)?$").matcher(line);
            if (!matcher.matches()) continue;
            if (token != null) throw new IOException("duplicate meshSecurity.enrollmentToken");
            token = matcher.group(1).trim();
            if ((token.startsWith("'") && token.endsWith("'"))
                    || (token.startsWith("\"") && token.endsWith("\""))) {
                token = token.substring(1, token.length() - 1);
            }
        }
        return token == null ? "" : token;
    }
}
