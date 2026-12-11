package com.servermesh.gateway.node;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.node.MeshNodeStatus;
import com.servermesh.common.world.NativeChunkDataProtocol;
import com.servermesh.common.world.BootstrapProfileProtocol;
import com.servermesh.common.security.MeshTls;
import com.servermesh.common.security.MeshEnrollmentProtocol;
import com.servermesh.gateway.security.GatewayMeshSecurity;
import com.servermesh.gateway.provision.GatewayBootstrapProfiles;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.io.OutputStreamWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * JSON-lines node transport server.
 *
 * v1: shard HELLO/STATUS/liveness.
 * v2: gateway REQUEST -> shard REPLY on the same persistent socket.
 * Heavy chunk data still uses HTTP; this channel is for small control/gameplay
 * operations during the request/reply migration.
 */
public final class PersistentTransportServer implements AutoCloseable {
    @FunctionalInterface
    public interface PushHandler {
        void handle(String shardId, String operation, JsonNode payload);
    }

    private record Pending(String shardId, String operation, CompletableFuture<JsonNode> future) {}

    private static final class Session {
        private final String shardId;
        private final Socket socket;
        private final BufferedWriter writer;
        private final Object writeLock = new Object();

        private Session(String shardId, Socket socket, BufferedWriter writer) {
            this.shardId = shardId;
            this.socket = socket;
            this.writer = writer;
        }

    public void send(ObjectMapper mapper, Map<String, Object> envelope) throws IOException {
            synchronized (writeLock) {
                writer.write(mapper.writeValueAsString(envelope));
                writer.newLine();
                writer.flush();
            }
        }

    public void closeQuietly() {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    private final ObjectMapper mapper;
    private final PersistentNodeRegistry registry;
    private final String host;
    private final int port;
    private final ExecutorService executor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "servermesh-gateway-transport");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private volatile PushHandler pushHandler;
    private volatile NativeChunkDataServer nativeChunks;
    private volatile GatewayBootstrapProfiles bootstrapProfiles;
    private volatile GatewayMeshSecurity autoSecurity;
    private volatile boolean running;
    private ServerSocket serverSocket;

    public PersistentTransportServer(ObjectMapper mapper, PersistentNodeRegistry registry, String host, int port) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.host = host == null || host.isBlank() ? "0.0.0.0" : host;
        this.port = port;
    }

    public void setNativeChunkDataServer(NativeChunkDataServer nativeChunks) {
        this.nativeChunks = nativeChunks;
    }

    public void setBootstrapProfiles(GatewayBootstrapProfiles bootstrapProfiles) {
        this.bootstrapProfiles = bootstrapProfiles;
    }

    public void setAutoSecurity(GatewayMeshSecurity autoSecurity) {
        this.autoSecurity = autoSecurity;
    }

    public void setPushHandler(PushHandler pushHandler) {
        this.pushHandler = pushHandler;
    }

    public void start() throws Exception {
        if (running) return;
        running = true;
        serverSocket = MeshTls.listen(host, port);
        executor.execute(this::acceptLoop);
        System.out.printf("[gateway] persistent mesh transport listening on %s:%d%n", host, port);
    }

    public boolean hasSession(String shardId) {
        Session session = sessions.get(shardId);
        return session != null && !session.socket.isClosed();
    }

    <T> T request(String shardId, String operation, Object body, Class<T> responseType, Duration timeout)
            throws IOException, InterruptedException, TimeoutException {
        Session session = sessions.get(shardId);
        if (session == null || session.socket.isClosed()) {
            throw new IOException("no persistent session for shard " + shardId);
        }

        String messageId = UUID.randomUUID().toString();
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pending.put(messageId, new Pending(shardId, operation, future));
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("messageId", messageId);
        envelope.put("type", "REQUEST");
        envelope.put("shardId", shardId);
        envelope.put("operation", operation);
        envelope.put("time", Instant.now().toString());
        envelope.put("body", body);

        try {
            session.send(mapper, envelope);
            long timeoutMillis = Math.max(100L, timeout == null ? 1500L : timeout.toMillis());
            JsonNode reply = future.get(timeoutMillis, TimeUnit.MILLISECONDS);
            if (reply.has("__transportError")) {
                throw new IOException(reply.path("__transportError").asText("persistent transport error"));
            }
            return mapper.treeToValue(reply, responseType);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof IOException io) throw io;
            throw new IOException(cause.getMessage(), cause);
        } finally {
            pending.remove(messageId);
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                socket.setTcpNoDelay(true);
                executor.execute(() -> handle(socket));
            } catch (Exception e) {
                if (running) {
                    System.err.println("[gateway] persistent transport accept failed: " + e.getMessage());
                }
            }
        }
    }

    private void handle(Socket socket) {
        try {
            // Bound the initial protocol preamble to avoid idle connections
            // occupying unlimited transport handler threads.
            socket.setSoTimeout(10000);
            // Reject plaintext and unauthenticated clients before parsing any mesh frame.
            if (!(socket instanceof javax.net.ssl.SSLSocket ssl)) {
                throw new IOException("internal mesh port requires TLS 1.3");
            }
            ssl.startHandshake();
            PushbackInputStream input = new PushbackInputStream(socket.getInputStream(), 4);
            byte[] signature = input.readNBytes(4);
            if (signature.length != 4) {
                socket.close();
                return;
            }
            int prefix = java.nio.ByteBuffer.wrap(signature).getInt();
            if (prefix == MeshEnrollmentProtocol.MAGIC) {
                GatewayMeshSecurity security = autoSecurity;
                if (security == null) throw new IOException("automatic mesh enrollment disabled");
                try (socket) {
                    socket.setSoTimeout(8000);
                    String shard = MeshEnrollmentProtocol.serve(ssl,
                            security::tokenFor, security::issue);
                    System.out.printf("[gateway] authenticated automatic mTLS enrollment shard=%s%n", shard);
                } catch (Exception e) {
                    throw new IOException("mesh enrollment failed: " + e.getMessage(), e);
                }
                return;
            }
            if (prefix == NativeChunkDataProtocol.MAGIC) {
                NativeChunkDataServer nativeServer = nativeChunks;
                if (nativeServer == null) {
                    socket.close();
                    return;
                }
                // Magic already consumed. The binary channel uses an independent
                // TCP session while sharing our one private Pterodactyl allocation.
                nativeServer.serve(socket, input);
                return;
            }
            if (prefix == BootstrapProfileProtocol.MAGIC) {
                GatewayBootstrapProfiles bootstrap = bootstrapProfiles;
                if (bootstrap == null) {
                    socket.close();
                    return;
                }
                try (socket) {
                    // One authenticated request and response; bound all socket reads.
                    socket.setSoTimeout(5000);
                    GatewayMeshSecurity security = autoSecurity;
                    if (security != null) {
                        security.requireAuthorized(socket, MeshTls.shardId(socket));
                    }
                    bootstrap.serve(socket);
                }
                return;
            }
            input.unread(signature);
            socket.setSoTimeout(0); // legacy JSON-lines is long-lived
            handleJson(socket, input);
        } catch (IOException e) {
            System.err.printf("[gateway] transport session failed: %s%n", e.getMessage());
            try { socket.close(); } catch (IOException ignored) {}
        }
    }

    private void handleJson(Socket socket, InputStream input) {
        String shardId = null;
        Session session = null;
        try (socket;
             BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
             BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (running && (line = reader.readLine()) != null) {
                JsonNode envelope = mapper.readTree(line);
                String type = envelope.path("type").asText("");
                String envelopeShard = envelope.path("shardId").asText("");
                if (session != null && !envelopeShard.isBlank()
                        && !session.shardId.equals(envelopeShard)) {
                    throw new IOException("attempt to change authenticated shard identity");
                }
                if (!"HELLO".equals(type) && session == null) {
                    throw new IOException("expected authenticated HELLO before all mesh operations");
                }
                if ("HELLO".equals(type)) {
                    if (session != null) throw new IOException("duplicate HELLO on established session");
                    JsonNode body = envelope.path("body");
                    String backend = body.path("backend").asText("unknown");
                    String protocol = body.path("protocol").asText("unknown");
                    if (shardId == null || shardId.isBlank()) {
                        shardId = body.path("shardId").asText("");
                    }
                    if (shardId == null || shardId.isBlank()) {
                        throw new IOException("HELLO missing shardId");
                    }
                    GatewayMeshSecurity security = autoSecurity;
                    if (security != null) security.requireAuthorized(socket, shardId);
                    else MeshTls.requireShard(socket, shardId);
                    Session next = new Session(shardId, socket, writer);
                    Session previous = sessions.put(shardId, next);
                    if (previous != null && previous != next) {
                        previous.closeQuietly();
                    }
                    session = next;
                    System.out.printf("[gateway] persistent node connected: shard=%s backend=%s protocol=%s%n", shardId, backend, protocol);
                } else if ("STATUS".equals(type)) {
                    MeshNodeStatus status = mapper.treeToValue(envelope.path("body"), MeshNodeStatus.class);
                    if (status == null || !session.shardId.equals(status.shardId())) {
                        throw new IOException("STATUS shard identity does not match authenticated session");
                    }
                    registry.update(status);
                } else if ("REPLY".equals(type)) {
                    handleReply(session.shardId, envelope);
                } else if ("PUSH".equals(type)) {
                    handlePush(shardId, envelope);
                } else {
                    System.out.printf("[gateway] persistent transport ignored message type=%s shard=%s%n", type, envelopeShard);
                }
            }
        } catch (Exception e) {
            if (running) {
                System.err.printf("[gateway] persistent transport client disconnected shard=%s: %s%n", shardId == null ? "unknown" : shardId, e.getMessage());
            }
        } finally {
            // Only the STILL-CURRENT authenticated session may unregister a
            // shard or invalidate its health/pending requests. A rejected
            // HELLO or replaced old socket must never knock out the real owner.
            if (session != null && sessions.remove(session.shardId, session)) {
                failPendingForShard(session.shardId, "persistent node disconnected");
                registry.markDisconnected(session.shardId);
                System.out.printf("[gateway] persistent node disconnected: shard=%s%n", session.shardId);
            }
        }
    }


    private void handlePush(String shardId, JsonNode envelope) {
        PushHandler handler = pushHandler;
        if (handler == null) {
            return;
        }
        JsonNode body = envelope.path("body");
        String operation = body.path("operation").asText("");
        JsonNode payload = body.path("payload");
        if (operation.isBlank()) {
            System.out.printf("[gateway] persistent PUSH missing operation from shard=%s%n", shardId);
            return;
        }
        try {
            handler.handle(shardId, operation, payload);
        } catch (Exception e) {
            System.err.printf("[gateway] persistent PUSH failed shard=%s operation=%s: %s%n",
                    shardId == null ? "unknown" : shardId, operation, e.getMessage());
        }
    }

    private void handleReply(String authenticatedShardId, JsonNode envelope) throws IOException {
        String replyTo = envelope.path("replyTo").asText("");
        if (replyTo.isBlank()) return;
        Pending pendingRequest = pending.get(replyTo);
        if (pendingRequest == null) return;
        if (!pendingRequest.shardId.equals(authenticatedShardId)) {
            throw new IOException("mTLS shard attempted to reply to another shard's request");
        }
        if (!pending.remove(replyTo, pendingRequest)) return;
        boolean ok = !envelope.has("ok") || envelope.path("ok").asBoolean(true);
        JsonNode body = envelope.path("body");
        if (!ok) {
            String message = body.path("message").asText("persistent request failed");
            pendingRequest.future().complete(mapper.valueToTree(Map.of("__transportError", message)));
            return;
        }
        pendingRequest.future().complete(body);
    }

    private void failPendingForShard(String shardId, String message) {
        for (Map.Entry<String, Pending> entry : pending.entrySet()) {
            Pending request = entry.getValue();
            if (request.shardId().equals(shardId) && pending.remove(entry.getKey(), request)) {
                request.future().complete(mapper.valueToTree(Map.of("__transportError", message + " during " + request.operation())));
            }
        }
    }

    @Override
    public void close() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception ignored) {
        }
        for (Session session : sessions.values()) {
            session.closeQuietly();
        }
        sessions.clear();
        if (nativeChunks != null) nativeChunks.close();
        executor.shutdownNow();
    }
}