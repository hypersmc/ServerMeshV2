package com.servermesh.common.world;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Map;
import java.util.function.Function;

/**
 * Separate, mutually authenticated, single-request bootstrap protocol on the
 * existing private Gateway transport listener. Wire prefix is SMBP, distinct
 * from binary chunks (SMBC) and persistent JSONL control messages.
 *
 * HMAC binds the shard, challenge, direction and exact returned profile bytes.
 * A fresh server challenge prevents replay; no credentials are sent in clear.
 * This is authenticity, not encryption: use a trusted, private transport network.
 */
public final class BootstrapProfileProtocol {
    public static final int MAGIC = 0x534D4250; // SMBP
    public static final int VERSION = 1;
    public static final int MAX_PROFILE_BYTES = 16384;
    private static final int DIGEST_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private BootstrapProfileProtocol() {}

    public static void validateSecret(String secret) {
        if (secret == null || secret.length() < 32 || secret.length() > 512 || secret.isBlank()) {
            throw new IllegalArgumentException("bootstrap secret must be a unique random value "
                    + "of 32-512 characters for each shard");
        }
    }

    public static byte[] fetch(Socket socket, String shardId, String secret) throws IOException {
        validateSecret(secret);
        if (shardId == null || shardId.isBlank() || shardId.length() > 128) {
            throw new IOException("invalid bootstrap shard ID");
        }
        DataInputStream in = new DataInputStream(socket.getInputStream());
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        out.writeInt(MAGIC);
        out.writeByte(VERSION);
        out.writeUTF(shardId);
        out.flush();
        byte[] challenge = new byte[DIGEST_BYTES];
        in.readFully(challenge);
        out.write(sign(secret, "request", shardId, challenge, new byte[0]));
        out.flush();
        if (in.readUnsignedByte() != 1) {
            throw new IOException("bootstrap request was not authorized for shard " + shardId);
        }
        int length = in.readInt();
        if (length <= 0 || length > MAX_PROFILE_BYTES) {
            throw new IOException("invalid bootstrap profile length " + length);
        }
        byte[] body = new byte[length];
        in.readFully(body);
        byte[] signature = new byte[DIGEST_BYTES];
        in.readFully(signature);
        if (!MessageDigest.isEqual(signature, sign(secret, "response", shardId, challenge, body))) {
            throw new IOException("Gateway bootstrap profile signature verification failed");
        }
        return body;
    }

    /** Called with four MAGIC bytes already consumed by the Gateway listener. */
    public static String serve(Socket socket, Map<String, String> secrets,
                               Function<String, byte[]> profileSupplier) throws IOException {
        DataInputStream in = new DataInputStream(socket.getInputStream());
        DataOutputStream out = new DataOutputStream(socket.getOutputStream());
        if (in.readUnsignedByte() != VERSION) {
            throw new IOException("unsupported bootstrap protocol version");
        }
        String shardId = in.readUTF();
        if (shardId.isBlank() || shardId.length() > 128 || !secrets.containsKey(shardId)) {
            throw new IOException("unknown bootstrap shard");
        }
        String secret = secrets.get(shardId);
        validateSecret(secret);
        byte[] challenge = new byte[DIGEST_BYTES];
        RANDOM.nextBytes(challenge);
        out.write(challenge);
        out.flush();
        byte[] supplied = new byte[DIGEST_BYTES];
        in.readFully(supplied);
        if (!MessageDigest.isEqual(supplied, sign(secret, "request", shardId, challenge, new byte[0]))) {
            out.writeByte(0);
            out.flush();
            throw new IOException("bootstrap authentication failed for shard " + shardId);
        }
        byte[] body = profileSupplier.apply(shardId);
        if (body == null || body.length < 1 || body.length > MAX_PROFILE_BYTES) {
            out.writeByte(0);
            out.flush();
            throw new IOException("bootstrap profile unavailable for shard " + shardId);
        }
        out.writeByte(1);
        out.writeInt(body.length);
        out.write(body);
        out.write(sign(secret, "response", shardId, challenge, body));
        out.flush();
        return shardId;
    }

    private static byte[] sign(String secret, String direction, String shardId,
                               byte[] challenge, byte[] body) throws IOException {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update("ServerMesh-bootstrap-v1".getBytes(StandardCharsets.US_ASCII));
            mac.update((byte) 0);
            mac.update(direction.getBytes(StandardCharsets.US_ASCII));
            mac.update((byte) 0);
            mac.update(shardId.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            mac.update(challenge);
            mac.update(body);
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IOException("bootstrap HMAC unavailable", e);
        }
    }
}
