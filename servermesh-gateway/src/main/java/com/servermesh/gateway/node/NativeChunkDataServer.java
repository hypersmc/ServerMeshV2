package com.servermesh.gateway.node;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.diagnostics.ChunkPipelineTimings;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.ChunkSnapshotBinaryCodec;
import com.servermesh.common.world.NativeChunkDataProtocol;
import com.servermesh.common.security.MeshTls;
import com.servermesh.gateway.security.GatewayMeshSecurity;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Independent bulk data socket on the same private port as mesh control.
 * A separate TCP connection avoids blocking gameplay control behind chunk frames.
 * Outstanding requests belong to a specific socket generation, never just a shard ID.
 */
public final class NativeChunkDataServer implements AutoCloseable {
    private final String sharedSecret;
    private final Set<String> allowedShards;
    private final ObjectMapper mapper;
    private final boolean timingEnabled;
    private final Map<String, ChunkPipelineTimings> timingByShard = new ConcurrentHashMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final AtomicLong requestIds = new AtomicLong();
    private final AtomicLong completed = new AtomicLong();
    private final AtomicLong receivedBytes = new AtomicLong();
    private volatile GatewayMeshSecurity autoSecurity;
    private volatile boolean closed;

    public NativeChunkDataServer(String sharedSecret, Set<String> allowedShards, ObjectMapper mapper) {
        this(sharedSecret, allowedShards, mapper, false);
    }

    public NativeChunkDataServer(String sharedSecret, Set<String> allowedShards,
                                 ObjectMapper mapper, boolean timingEnabled) {
        this(sharedSecret, allowedShards, mapper, timingEnabled, null);
    }

    /**
     * With automatic mTLS enrollment, each shard's existing private pairing
     * token supplies the independent native TCP HMAC key unless an explicit
     * shared secret is configured. Manual/external PKI still requires an
     * explicit random shared secret.
     */
    public NativeChunkDataServer(String sharedSecret, Set<String> allowedShards,
                                 ObjectMapper mapper, boolean timingEnabled,
                                 GatewayMeshSecurity autoSecurity) {
        if (sharedSecret == null || sharedSecret.isBlank()) {
            if (autoSecurity == null) {
                NativeChunkDataProtocol.validateSecret(sharedSecret);
            }
        } else {
            NativeChunkDataProtocol.validateSecret(sharedSecret);
        }
        this.autoSecurity = autoSecurity;
        this.timingEnabled = timingEnabled;
        this.sharedSecret = sharedSecret;
        this.allowedShards = Set.copyOf(allowedShards);
        this.mapper = mapper;
    }

    /** The parent transport already consumed the initial SMBC magic. Owns socket lifecycle. */
    void serve(Socket socket, InputStream source) {
        Session session = null;
        String shardId = null;
        String phase = "authenticating";
        long registeredAtNanos = -1L;
        try (socket) {
            socket.setSoTimeout(10000); // bounded authentication
            DataInputStream input = new DataInputStream(source);
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            GatewayMeshSecurity security = autoSecurity;
            if (security != null) {
                // Verify the live certificate and its current Gateway-issued
                // fingerprint BEFORE choosing the claimed shard's HMAC key.
                String authenticatedShard = MeshTls.shardId(socket);
                security.requireAuthorized(socket, authenticatedShard);
                shardId = NativeChunkDataProtocol.serverHandshake(input, output, claimed -> {
                    if (!authenticatedShard.equals(claimed)) return null;
                    return sharedSecret != null && !sharedSecret.isBlank()
                            ? sharedSecret : security.tokenFor(claimed);
                });
            } else {
                shardId = NativeChunkDataProtocol.serverHandshake(input, output, sharedSecret);
                MeshTls.requireShard(socket, shardId);
            }
            if (!allowedShards.contains(shardId)) {
                throw new IOException("native chunk connection for unconfigured shard " + shardId);
            }
            if (closed) throw new IOException("native chunk gateway already closed");
            socket.setSoTimeout(0);
            session = new Session(socket, output);
            Session previous = sessions.put(shardId, session);
            if (previous != null) previous.close("replaced by a new native chunk connection");
            registeredAtNanos = System.nanoTime();
            phase = "reading responses";
            System.out.printf("[gateway] native chunk TCP connected shard=%s%n", shardId);
            while (!closed && !socket.isClosed()) {
                NativeChunkDataProtocol.Response response = NativeChunkDataProtocol.readResponse(input);
                session.complete(response);
            }
        } catch (Exception e) {
            if (!closed) {
                long uptimeMillis = registeredAtNanos < 0L ? 0L
                        : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - registeredAtNanos);
                String explanation = e.getMessage();
                if (explanation == null || explanation.isBlank()) {
                    explanation = e instanceof java.io.EOFException
                            ? "Paper closed the native chunk stream"
                            : "(no exception message)";
                }
                System.err.printf(
                        "[gateway] native chunk TCP disconnected shard=%s phase=%s uptimeMs=%d cause=%s: %s%n",
                        shardId == null ? "unverified" : shardId, phase, uptimeMillis,
                        e.getClass().getSimpleName(), explanation);
            }
        } finally {
            if (session != null) {
                // Only the socket currently owning the shard can remove its registration.
                sessions.remove(shardId, session);
                session.close("native chunk channel disconnected");
            }
        }
    }

    public boolean isConnected(String shardId) {
        Session s = sessions.get(shardId);
        return s != null && !s.closed;
    }

    public ChunkSnapshot request(ShardRoute shard, int chunkX, int chunkZ,
                                 long timeoutMillis) throws IOException, InterruptedException {
        if (closed) throw new IOException("native chunk transport closed");
        Session session = sessions.get(shard.shardId());
        if (session == null || session.closed) {
            throw new IOException("native chunk connection not ready for " + shard.shardId()
                    + "; check matching Paper nativeChunkTransport configuration");
        }
        long startedAt = timingEnabled ? System.nanoTime() : 0L;
        long id = requestIds.incrementAndGet();
        Session.Reply reply = session.request(id, shard.dimension(), chunkX, chunkZ,
                Math.max(500L, timeoutMillis));
        byte[] wire = reply.payload();
        ChunkSnapshot snapshot = ChunkSnapshotBinaryCodec.decode(wire, mapper);
        if (!shard.shardId().equals(snapshot.shardId())
                || !shard.dimension().equals(snapshot.dimension())
                || chunkX != snapshot.chunkX() || chunkZ != snapshot.chunkZ()) {
            throw new IOException("native chunk identity mismatch for " + shard.shardId());
        }
        if (timingEnabled) {
            long doneAt = System.nanoTime();
            ChunkPipelineTimings timings = timingByShard.computeIfAbsent(shard.shardId(),
                    idKey -> new ChunkPipelineTimings(true, "gateway-native", idKey,
                            System.out::println, "SlotWait", "ReplyWall", "Decode", "Total"));
            timings.record(reply.slotWaitNanos(), reply.replyWallNanos(),
                    Math.max(0L, doneAt - startedAt - reply.slotWaitNanos() - reply.replyWallNanos()),
                    doneAt - startedAt);
        }
        long count = completed.incrementAndGet();
        long total = receivedBytes.addAndGet(wire.length);
        if (count % 128 == 0) {
            System.out.printf("[gateway] native chunks=%d wireBytes=%d avgBytes=%d%n",
                    count, total, total / count);
        }
        return snapshot;
    }

    @Override
    public void close() {
        closed = true;
        for (Session session : sessions.values()) session.close("native gateway shutting down");
        sessions.clear();
    }

    private static final class Session {
        private final Socket socket;
        private final DataOutputStream output;
        private final Object writeLock = new Object();
        private final Semaphore slots = new Semaphore(32);
        private final Map<Long, CompletableFuture<byte[]>> pending = new ConcurrentHashMap<>();
        private volatile boolean closed;

        Session(Socket socket, DataOutputStream output) {
            this.socket = socket;
            this.output = output;
        }

        record Reply(byte[] payload, long slotWaitNanos, long replyWallNanos) { }

        Reply request(long id, String dimension, int cx, int cz, long timeout)
                throws IOException, InterruptedException {
            long startedAt = System.nanoTime();
            if (!slots.tryAcquire(timeout, TimeUnit.MILLISECONDS)) {
                throw new IOException("native chunk pending request limit reached");
            }
            long acquiredAt = System.nanoTime();
            CompletableFuture<byte[]> future = new CompletableFuture<>();
            try {
                if (closed) throw new IOException("native chunk session replaced");
                pending.put(id, future);
                synchronized (writeLock) {
                    if (closed) throw new IOException("native chunk session replaced");
                    NativeChunkDataProtocol.writeRequest(output, id, dimension, cx, cz);
                    output.flush();
                }
                try {
                    byte[] payload = future.get(timeout, TimeUnit.MILLISECONDS);
                    return new Reply(payload, acquiredAt - startedAt, System.nanoTime() - acquiredAt);
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof IOException io) throw io;
                    throw new IOException("native chunk request failed", cause);
                } catch (TimeoutException e) {
                    throw new IOException("native chunk request timed out at " + cx + "," + cz, e);
                }
            } finally {
                pending.remove(id, future);
                slots.release();
            }
        }

        void complete(NativeChunkDataProtocol.Response response) {
            CompletableFuture<byte[]> future = pending.remove(response.id());
            if (future == null) return; // timed out or replaced; never affect another session
            if (response.error() != null) {
                future.completeExceptionally(new IOException("Paper native chunk error: " + response.error()));
            } else {
                future.complete(response.payload());
            }
        }

        void close(String reason) {
            if (closed) return;
            closed = true;
            try { socket.close(); } catch (IOException ignored) {}
            for (CompletableFuture<byte[]> future : pending.values()) {
                future.completeExceptionally(new IOException(reason));
            }
            pending.clear();
        }
    }
}
