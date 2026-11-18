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
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Paper -> gateway independent bulk TCP connection on the existing gateway
 * transport port. The socket reader never touches Bukkit world state:
 * chunk capture delegates to the caller's main-thread-safe action service,
 * and palette/compression processing runs on bounded worker threads.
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
    private final SnapshotSupplier snapshots;
    private final ChunkPipelineTimings stageTimings;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(48),
            task -> {
                Thread thread = new Thread(task, "servermesh-native-chunk-worker");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private volatile boolean running;
    private volatile Socket active;
    private Thread connector;

    public NativeChunkDataClient(String shardId, String host, int port, String secret,
                                 ObjectMapper mapper, SnapshotSupplier snapshots) {
        this(shardId, host, port, secret, mapper, snapshots, false);
    }

    public NativeChunkDataClient(String shardId, String host, int port, String secret,
                                 ObjectMapper mapper, SnapshotSupplier snapshots, boolean timingEnabled) {
        NativeChunkDataProtocol.validateSecret(secret);
        this.shardId = shardId;
        this.host = host;
        this.port = port;
        this.secret = secret;
        this.mapper = mapper;
        this.snapshots = snapshots;
        this.stageTimings = new ChunkPipelineTimings(timingEnabled,
                "paper-native", shardId, System.out::println,
                "WorkerQueue", "SyncCaptureWall", "Encode", "WriteAndFlush", "Total");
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
                System.out.printf("[servermesh] native binary chunk TCP connected shard=%s gateway=%s:%d%n",
                        shardId, host, port);

                Object writeLock = new Object();
                while (running && !socket.isClosed()) {
                    NativeChunkDataProtocol.Request request = NativeChunkDataProtocol.readRequest(input);
                    try {
                        final boolean timing = stageTimings.enabled();
                        final long receivedAt = timing ? System.nanoTime() : 0L;
                        workers.execute(() -> {
                            long workerAt = timing ? System.nanoTime() : 0L;
                            try {
                                // actions.chunkSnapshot includes the wait for Bukkit's main
                                // thread, its chunk acquisition, and its snapshot capture.
                                ChunkSnapshot captured = snapshots.get(new ChunkSnapshotRequest(
                                        request.dimension(), request.chunkX(), request.chunkZ()));
                                long capturedAt = timing ? System.nanoTime() : 0L;
                                byte[] encoded = ChunkSnapshotBinaryCodec.encode(captured, mapper);
                                long encodedAt = timing ? System.nanoTime() : 0L;
                                synchronized (writeLock) {
                                    NativeChunkDataProtocol.writeResponse(output, request.id(), encoded, null);
                                    output.flush();
                                }
                                if (timing) {
                                    long sentAt = System.nanoTime();
                                    stageTimings.record(workerAt - receivedAt,
                                            capturedAt - workerAt, encodedAt - capturedAt,
                                            sentAt - encodedAt, sentAt - receivedAt);
                                }
                            } catch (Exception e) {
                                sendError(output, writeLock, request.id(), e.getMessage());
                            }
                        });
                    } catch (RejectedExecutionException e) {
                        sendError(output, writeLock, request.id(), "native chunk capture queue is full");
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
        workers.shutdownNow();
    }
}
