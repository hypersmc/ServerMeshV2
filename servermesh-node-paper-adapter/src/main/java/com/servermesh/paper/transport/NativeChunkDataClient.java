package com.servermesh.paper.transport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.diagnostics.ChunkPipelineTimings;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.ChunkSnapshotBinaryCodec;
import com.servermesh.common.world.ChunkSnapshotRequest;
import com.servermesh.common.world.NativeChunkDataProtocol;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Paper -> gateway independent bulk TCP connection on the existing gateway
 * transport port. The socket reader never touches Bukkit world state:
 * chunk capture delegates to the caller's main-thread-safe action service,
 * and palette/compression processing runs on independent bounded workers.
 * Each connection owns its queues so disconnected sessions cannot contaminate
 * the next gateway session.
 */
public final class NativeChunkDataClient implements AutoCloseable {
    @FunctionalInterface
    public interface SnapshotSupplier {
        ChunkSnapshot get(ChunkSnapshotRequest request) throws Exception;
    }

    private final String shardId;
    private final String host;
    private final int port;
    private final String secret;
    private final ObjectMapper mapper;
    private static final int CAPTURE_WORKERS = 2;
    private static final int ENCODE_WORKERS = 4;
    // Match the gateway's 32 outstanding native requests per shard; bound
    // pending captures AND retained encoded-input snapshots with one permit.
    private static final int MAX_IN_FLIGHT = 32;

    private final SnapshotSupplier snapshots;
    private final ChunkPipelineTimings stageTimings;
    private final Consumer<String> timingLog;
    private volatile boolean running;
    private volatile Socket active;
    private Thread connector;

    public NativeChunkDataClient(String shardId, String host, int port, String secret,
                                 ObjectMapper mapper, SnapshotSupplier snapshots) {
        this(shardId, host, port, secret, mapper, snapshots, false);
    }

    public NativeChunkDataClient(String shardId, String host, int port, String secret,
                                 ObjectMapper mapper, SnapshotSupplier snapshots, boolean timingEnabled) {
        this(shardId, host, port, secret, mapper, snapshots, timingEnabled, System.out::println);
    }

    public NativeChunkDataClient(String shardId, String host, int port, String secret,
                                 ObjectMapper mapper, SnapshotSupplier snapshots,
                                 boolean timingEnabled, Consumer<String> timingLog) {
        NativeChunkDataProtocol.validateSecret(secret);
        this.shardId = shardId;
        this.host = host;
        this.port = port;
        this.secret = secret;
        this.mapper = mapper;
        this.snapshots = snapshots;
        this.timingLog = timingLog;
        this.stageTimings = new ChunkPipelineTimings(timingEnabled,
                "paper-native", shardId, timingLog,
                "WorkerQueue", "SyncCaptureWall", "EncodeQueue",
                "Encode", "WriteAndFlush", "Total");
    }

    public void start() {
        if (running) return;
        running = true;
        connector = new Thread(this::loop, "servermesh-native-chunk-connect-" + shardId);
        connector.setDaemon(true);
        connector.start();
    }

    private void loop() {
        while (running) {
            String phase = "connecting";
            long authenticatedAtNanos = -1L;
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), 3000);
                phase = "authenticating";
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(10000); // authentication must finish promptly
                DataInputStream input = new DataInputStream(socket.getInputStream());
                DataOutputStream output = new DataOutputStream(socket.getOutputStream());
                NativeChunkDataProtocol.clientHandshake(input, output, shardId, secret);
                socket.setSoTimeout(0);
                authenticatedAtNanos = System.nanoTime();
                phase = "reading requests";
                active = socket;
                timingLog.accept("[servermesh] native binary chunk TCP connected shard="
                        + shardId + " gateway=" + host + ":" + port);

                Object writeLock = new Object();
                // Capture can block on Paper's main thread; encoding must not
                // monopolize those capture workers. The complete lifecycle is
                // bounded to MAX_IN_FLIGHT even when encoding lags behind.
                try (BoundedChunkPipeline<CapturedChunk> pipeline =
                             new BoundedChunkPipeline<>(CAPTURE_WORKERS, ENCODE_WORKERS,
                                     MAX_IN_FLIGHT, "servermesh-native-chunk")) {
                    while (running && !socket.isClosed()) {
                        NativeChunkDataProtocol.Request request = NativeChunkDataProtocol.readRequest(input);
                        final boolean timing = stageTimings.enabled();
                        final long receivedAt = timing ? System.nanoTime() : 0L;
                        boolean accepted = pipeline.submit(
                                () -> {
                                    if (socket.isClosed()) throw new IOException("native chunk session closed");
                                    long captureStartedAt = timing ? System.nanoTime() : 0L;
                                    ChunkSnapshot snapshot = snapshots.get(new ChunkSnapshotRequest(
                                            request.dimension(), request.chunkX(), request.chunkZ()));
                                    long capturedAt = timing ? System.nanoTime() : 0L;
                                    return new CapturedChunk(snapshot, captureStartedAt, capturedAt);
                                },
                                captured -> {
                                    if (socket.isClosed()) throw new IOException("native chunk session closed");
                                    long encodeStartedAt = timing ? System.nanoTime() : 0L;
                                    byte[] encoded = ChunkSnapshotBinaryCodec.encode(captured.snapshot(), mapper);
                                    long encodedAt = timing ? System.nanoTime() : 0L;
                                    synchronized (writeLock) {
                                        NativeChunkDataProtocol.writeResponse(output, request.id(), encoded, null);
                                        output.flush();
                                    }
                                    if (timing) {
                                        long sentAt = System.nanoTime();
                                        long count = stageTimings.record(
                                                captured.captureStartedAt() - receivedAt,
                                                captured.capturedAt() - captured.captureStartedAt(),
                                                encodeStartedAt - captured.capturedAt(),
                                                encodedAt - encodeStartedAt,
                                                sentAt - encodedAt, sentAt - receivedAt);
                                        // Do not spam per-chunk queues; give one bounded
                                        // status sample alongside the stage averages.
                                        if (count > 0 && count % 128 == 0) {
                                            timingLog.accept("chunkpipeline shard=" + shardId
                                                    + " inFlight=" + pipeline.inFlight()
                                                    + " captureQueued=" + pipeline.captureQueued()
                                                    + " encodeQueued=" + pipeline.encodeQueued()
                                                    + " captureWorkers=" + CAPTURE_WORKERS
                                                    + " encodeWorkers=" + ENCODE_WORKERS
                                                    + " maxInFlight=" + MAX_IN_FLIGHT);
                                        }
                                    }
                                },
                                e -> sendError(output, writeLock, request.id(), e.getMessage()));
                        if (!accepted) {
                            sendError(output, writeLock, request.id(),
                                    "native chunk pipeline capacity exhausted");
                        }
                    }
                }
            } catch (Exception e) {
                if (running) {
                    long uptimeMillis = authenticatedAtNanos < 0L ? 0L
                            : TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - authenticatedAtNanos);
                    String explanation = e.getMessage();
                    if (explanation == null || explanation.isBlank()) {
                        explanation = e instanceof java.io.EOFException
                                ? (authenticatedAtNanos < 0L
                                        ? "connection closed before authentication completed"
                                        : "gateway closed the native chunk stream")
                                : "(no exception message)";
                    }
                    System.err.printf(
                            "[servermesh] native chunk TCP disconnected shard=%s gateway=%s:%d phase=%s uptimeMs=%d cause=%s: %s; retrying%n",
                            shardId, host, port, phase, uptimeMillis,
                            e.getClass().getSimpleName(), explanation);
                }
            } finally {
                active = null;
            }
            if (running) {
                try { Thread.sleep(1500L); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private record CapturedChunk(ChunkSnapshot snapshot, long captureStartedAt, long capturedAt) { }

    private static void sendError(DataOutputStream output, Object lock, long requestId, String reason) {
        try {
            synchronized (lock) {
                NativeChunkDataProtocol.writeResponse(output, requestId, null,
                        reason == null || reason.isBlank() ? "unknown chunk capture failure" : reason);
                output.flush();
            }
        } catch (IOException ignored) {
            // Socket disconnect will trigger a reconnect, with no fallback to HTTP.
        }
    }

    @Override
    public void close() {
        running = false;
        Socket socket = active;
        if (socket != null) {
            try { socket.close(); } catch (IOException ignored) {}
        }
        if (connector != null) connector.interrupt();
    }
}
