package com.servermesh.nodeapi.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.node.MeshNodeStatus;
import com.servermesh.nodeapi.MeshNodeEndpoints;
import com.servermesh.common.security.MeshTls;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Supplier;

/**
 * JSON-lines persistent node transport used by demo nodes and the Paper adapter.
 *
 * v1: shard -> gateway HELLO/STATUS.
 * v2: gateway -> shard REQUEST, shard -> gateway REPLY on the same connection.
 *
 * This remains intentionally simple and text-based so it is easy to debug while
 * the higher-level mesh contract is still moving. Heavy chunk data still uses
 * HTTP for now; this channel is meant for small control/gameplay messages.
 */
public final class PersistentNodeStatusClient implements AutoCloseable {
    @FunctionalInterface
    public interface RequestHandler {
        Object handle(String operation, JsonNode body) throws Exception;
    }

    private final ObjectMapper mapper;
    private final String shardId;
    private final String backend;
    private final String gatewayHost;
    private final int gatewayPort;
    private final long heartbeatIntervalMillis;
    private final Supplier<MeshNodeStatus> statusSupplier;
    private final RequestHandler requestHandler;
    private final Object writeLock = new Object();
    private volatile BufferedWriter activeWriter;
    private final ScheduledExecutorService executor;
    // Prewarming may load hundreds of Paper chunks. Keep it off the JSONL
    // read/status loop, with a bounded queue and one prewarm worker per shard.
    private final ThreadPoolExecutor prewarmExecutor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8),
            runnable -> {
                Thread thread = new Thread(runnable, "servermesh-persistent-prewarm");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    // Keep socket reads and STATUS heartbeats responsive while Paper runs
    // main-thread world operations. Ordered mutations prevent reordering
    // block actions and inventory/session transitions.
    private final ThreadPoolExecutor orderedOperations = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(256),
            runnable -> {
                Thread thread = new Thread(runnable, "servermesh-tcp-ordered-actions");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private final ThreadPoolExecutor queries = new ThreadPoolExecutor(
            4, 4, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(256),
            runnable -> {
                Thread thread = new Thread(runnable, "servermesh-tcp-queries");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private volatile boolean running;

    public PersistentNodeStatusClient(ObjectMapper mapper,
                                      String shardId,
                                      String backend,
                                      String gatewayHost,
                                      int gatewayPort,
                                      long heartbeatIntervalMillis,
                                      Supplier<MeshNodeStatus> statusSupplier) {
        this(mapper, shardId, backend, gatewayHost, gatewayPort, heartbeatIntervalMillis, statusSupplier, null);
    }

    public PersistentNodeStatusClient(ObjectMapper mapper,
                                      String shardId,
                                      String backend,
                                      String gatewayHost,
                                      int gatewayPort,
                                      long heartbeatIntervalMillis,
                                      Supplier<MeshNodeStatus> statusSupplier,
                                      RequestHandler requestHandler) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.shardId = Objects.requireNonNull(shardId, "shardId");
        this.backend = backend == null || backend.isBlank() ? "unknown" : backend;
        this.gatewayHost = gatewayHost == null || gatewayHost.isBlank() ? "127.0.0.1" : gatewayHost;
        this.gatewayPort = gatewayPort;
        this.heartbeatIntervalMillis = Math.max(100L, heartbeatIntervalMillis);
        this.statusSupplier = Objects.requireNonNull(statusSupplier, "statusSupplier");
        this.requestHandler = requestHandler;
        this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "servermesh-node-transport-" + shardId);
            thread.setDaemon(true);
            return thread;
        });
    }

    public void start() {
        if (running) return;
        running = true;
        executor.execute(this::runLoop);
    }

    private void runLoop() {
        while (running) {
            try (Socket socket = MeshTls.connect(gatewayHost, gatewayPort);
                 BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(100);
                activeWriter = writer;
                send(writer, "HELLO", null, null, helloBody());
                System.out.printf("[servermesh] persistent transport connected to gateway %s:%d as %s%n", gatewayHost, gatewayPort, shardId);

                long nextStatusAt = 0L;
                while (running && !socket.isClosed()) {
                    long now = System.currentTimeMillis();
                    if (now >= nextStatusAt) {
                        send(writer, "STATUS", null, null, statusSupplier.get());
                        nextStatusAt = now + heartbeatIntervalMillis;
                    }

                    try {
                        String line = reader.readLine();
                        if (line == null) {
                            break;
                        }
                        handleInbound(writer, line);
                    } catch (SocketTimeoutException ignored) {
                        // Periodic wake-up for STATUS sends.
                    }
                }
                activeWriter = null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                activeWriter = null;
                if (running) {
                    System.err.printf("[servermesh] persistent transport disconnected for %s: %s%n", shardId, e.getMessage());
                    sleepQuietly(Math.min(3000L, Math.max(500L, heartbeatIntervalMillis * 2L)));
                }
            }
        }
    }


    /**
     * Sends a one-way shard -> gateway event on the persistent channel.
     * Returns false if the persistent channel is currently disconnected.
     */
    public boolean push(String operation, Object body) {
        BufferedWriter writer = activeWriter;
        if (writer == null || operation == null || operation.isBlank()) {
            return false;
        }
        try {
            send(writer, "PUSH", null, null, pushBody(operation, body));
            return true;
        } catch (Exception e) {
            if (running) {
                System.err.printf("[servermesh] persistent push failed for %s operation=%s: %s%n", shardId, operation, e.getMessage());
            }
            return false;
        }
    }

    private void handleInbound(BufferedWriter writer, String line) throws Exception {
        JsonNode envelope = mapper.readTree(line);
        String type = envelope.path("type").asText("");
        if (!"REQUEST".equals(type)) {
            // Future gateway push messages can be handled here.
            return;
        }

        String requestId = envelope.path("messageId").asText("");
        String operation = envelope.path("operation").asText("");
        JsonNode body = envelope.path("body");
        if (MeshNodeEndpoints.PREWARM_CHUNKS.equals(operation)) {
            try {
                prewarmExecutor.execute(() -> {
                    try {
                        handleRequestAndReply(writer, requestId, operation, body);
                    } catch (Exception e) {
                        System.err.printf("[servermesh] prewarm TCP reply failed shard=%s: %s%n",
                                shardId, e.getMessage());
                    }
                });
            } catch (RejectedExecutionException saturated) {
                sendError(writer, requestId, "prewarm queue full");
            }
            return;
        }
        // Read-only queries may run concurrently. All state-changing actions
        // use one ordered execution lane. Never block the heartbeat reader.
        ThreadPoolExecutor lane = isReadOnlyQuery(operation) ? queries : orderedOperations;
        try {
            lane.execute(() -> {
                try {
                    handleRequestAndReply(writer, requestId, operation, body);
                } catch (Exception e) {
                    System.err.printf("[servermesh] TCP action reply failed shard=%s operation=%s: %s%n",
                            shardId, operation, e.getMessage());
                }
            });
        } catch (RejectedExecutionException full) {
            sendError(writer, requestId, "TCP action queue full");
        }
    }

    private static boolean isReadOnlyQuery(String operation) {
        return MeshNodeEndpoints.WORLD_ENVIRONMENT_GET.equals(operation)
                || MeshNodeEndpoints.ENTITIES_NEAR.equals(operation)
                || MeshNodeEndpoints.PLAYERS_NEAR.equals(operation)
                || MeshNodeEndpoints.BLOCK_ENTITY.equals(operation)
                || MeshNodeEndpoints.PLAYER_BACKEND_STATUS.equals(operation)
                || MeshNodeEndpoints.PLAYER_BACKEND_INVENTORY.equals(operation)
                || MeshNodeEndpoints.PLAYER_BACKEND_STATE.equals(operation);
    }

    private void handleRequestAndReply(BufferedWriter writer, String requestId, String operation, JsonNode body) throws Exception {
        try {
            if (requestHandler == null) {
                throw new IllegalStateException("persistent request/reply is not enabled on this node");
            }
            if (operation.isBlank()) {
                throw new IllegalArgumentException("missing operation");
            }
            Object response = requestHandler.handle(operation, body);
            send(writer, "REPLY", requestId, null, response == null ? Map.of("ok", true) : response);
        } catch (Exception e) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            error.put("type", e.getClass().getSimpleName());
            send(writer, "REPLY", requestId, false, error);
        }
    }

    private void sendError(BufferedWriter writer, String requestId, String message) throws Exception {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("type", "PrewarmQueueRejected");
        send(writer, "REPLY", requestId, false, error);
    }

    private Map<String, Object> helloBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("shardId", shardId);
        body.put("backend", backend);
        body.put("time", Instant.now().toString());
        body.put("protocol", "servermesh-jsonl-request-reply-v2");
        return body;
    }


    private Map<String, Object> pushBody(String operation, Object payload) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operation", operation);
        body.put("payload", payload);
        return body;
    }

    private void send(BufferedWriter writer, String type, String replyTo, Boolean ok, Object body) throws Exception {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("messageId", UUID.randomUUID().toString());
        if (replyTo != null && !replyTo.isBlank()) {
            envelope.put("replyTo", replyTo);
        }
        envelope.put("type", type);
        envelope.put("shardId", shardId);
        if (ok != null) {
            envelope.put("ok", ok);
        }
        envelope.put("time", Instant.now().toString());
        envelope.put("body", body);
        synchronized (writeLock) {
            writer.write(mapper.writeValueAsString(envelope));
            writer.newLine();
            writer.flush();
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        running = false;
        executor.shutdownNow();
        prewarmExecutor.shutdownNow();
        orderedOperations.shutdownNow();
        queries.shutdownNow();
    }
}