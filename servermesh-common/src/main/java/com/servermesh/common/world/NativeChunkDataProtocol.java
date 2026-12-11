package com.servermesh.common.world;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/** Dedicated ServerMesh chunk data frames over TCP, independent of HTTP/JSON-lines. */
public final class NativeChunkDataProtocol {
    public static final int MAGIC = 0x534D4243; // SMBC
    public static final int VERSION = 1;
    public static final int REQUEST = 1;
    public static final int RESPONSE = 2;
    public static final int MAX_ERROR_CHARS = 512;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] DOMAIN = "ServerMesh-chunks-v1".getBytes(StandardCharsets.UTF_8);

    private NativeChunkDataProtocol() {}

    public static void validateSecret(String secret) {
        if (secret == null || secret.length() < 32) {
            throw new IllegalArgumentException("Native chunk TCP requires the same random sharedSecret "
                    + "(at least 32 characters) on gateway and Paper");
        }
    }

    public static void clientHandshake(DataInputStream input, DataOutputStream output,
                                       String shardId, String secret) throws IOException {
        validateSecret(secret);
        output.writeInt(MAGIC);
        output.writeByte(VERSION);
        output.writeUTF(shardId);
        output.flush();
        byte[] challenge = new byte[32];
        input.readFully(challenge);
        output.write(authDigest(secret, shardId, challenge));
        output.flush();
        if (input.readUnsignedByte() != 1) {
            throw new IOException("native chunk channel authentication failed");
        }
    }

    /** Called after the first four MAGIC bytes have already been inspected. */
    public static String serverHandshake(DataInputStream input, DataOutputStream output,
                                         String secret) throws IOException {
        validateSecret(secret);
        return serverHandshake(input, output, shardId -> secret);
    }

    /**
     * Per-shard challenge auth for auto-enrolled mTLS mode. The server must
     * first authenticate the TLS client certificate and bind its shardId;
     * this resolver only selects that shard's independent HMAC key.
     */
    public static String serverHandshake(DataInputStream input, DataOutputStream output,
                                         java.util.function.Function<String, String> secretForShard)
            throws IOException {
        int version = input.readUnsignedByte();
        if (version != VERSION) throw new IOException("unsupported native chunk version: " + version);
        String shardId = input.readUTF();
        if (shardId.isBlank() || shardId.length() > 128) {
            throw new IOException("invalid native chunk shard ID");
        }
        String secret = secretForShard.apply(shardId);
        validateSecret(secret);
        byte[] challenge = new byte[32];
        RANDOM.nextBytes(challenge);
        output.write(challenge);
        output.flush();
        byte[] expected = authDigest(secret, shardId, challenge);
        byte[] actual = new byte[32];
        input.readFully(actual);
        boolean ok = MessageDigest.isEqual(expected, actual);
        output.writeByte(ok ? 1 : 0);
        output.flush();
        if (!ok) throw new IOException("native chunk authentication rejected");
        return shardId;
    }

    private static byte[] authDigest(String secret, String shardId, byte[] challenge) throws IOException {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(DOMAIN);
            mac.update((byte) 0);
            mac.update(shardId.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            mac.update(challenge);
            return mac.doFinal();
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("native chunk HMAC unavailable", e);
        }
    }

    public static void writeRequest(DataOutputStream out, long id,
                                    String dimension, int chunkX, int chunkZ) throws IOException {
        out.writeByte(REQUEST);
        out.writeLong(id);
        out.writeUTF(dimension);
        out.writeInt(chunkX);
        out.writeInt(chunkZ);
    }

    public static Request readRequest(DataInputStream in) throws IOException {
        int type = in.readUnsignedByte();
        if (type != REQUEST) throw new IOException("unexpected native chunk request type " + type);
        long id = in.readLong();
        String dimension = in.readUTF();
        if (dimension.isBlank() || dimension.length() > 128) {
            throw new IOException("invalid native chunk dimension");
        }
        return new Request(id, dimension, in.readInt(), in.readInt());
    }

    public static void writeResponse(DataOutputStream out, long id, byte[] data,
                                     String error) throws IOException {
        out.writeByte(RESPONSE);
        out.writeLong(id);
        if (error != null) {
            out.writeByte(1);
            out.writeUTF(error.length() > MAX_ERROR_CHARS ? error.substring(0, MAX_ERROR_CHARS) : error);
        } else {
            if (data == null || data.length > ChunkSnapshotBinaryCodec.MAX_WIRE_BYTES) {
                throw new IOException("invalid chunk payload size");
            }
            out.writeByte(0);
            out.writeInt(data.length);
            out.write(data);
        }
    }

    public static Response readResponse(DataInputStream in) throws IOException {
        if (in.readUnsignedByte() != RESPONSE) throw new IOException("unexpected native chunk response type");
        long id = in.readLong();
        int status = in.readUnsignedByte();
        if (status == 1) return new Response(id, null, in.readUTF());
        if (status != 0) throw new IOException("unknown native chunk response status " + status);
        int count = in.readInt();
        if (count < 1 || count > ChunkSnapshotBinaryCodec.MAX_WIRE_BYTES) {
            throw new IOException("invalid native chunk frame size " + count);
        }
        byte[] bytes = new byte[count];
        in.readFully(bytes);
        return new Response(id, bytes, null);
    }

    public record Request(long id, String dimension, int chunkX, int chunkZ) {}
    public record Response(long id, byte[] payload, String error) {}
}
