package com.servermesh.node.transport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.security.MeshTls;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.ChunkSnapshotBinaryCodec;
import com.servermesh.common.world.NativeChunkDataProtocol;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.util.Objects;

/**
 * Minimal demo-world native TCP data sender. No HTTP listener or dependency on
 * Paper; full snapshot encoding is solely on this non-Minecraft demo worker.
 */
public final class DemoNativeChunkClient implements AutoCloseable {
    @FunctionalInterface
    public interface SnapshotSource {
        ChunkSnapshot load(int chunkX, int chunkZ) throws Exception;
    }

    private final String shardId;
    private final String dimension;
    private final String host;
    private final int port;
    private final String secret;
    private final ObjectMapper mapper;
    private final SnapshotSource source;
    private volatile boolean running;
    private volatile Socket active;
    private Thread worker;

    public DemoNativeChunkClient(String shardId, String dimension, String host, int port,
                                 String secret, ObjectMapper mapper, SnapshotSource source) {
        NativeChunkDataProtocol.validateSecret(secret);
        this.shardId = Objects.requireNonNull(shardId);
        this.dimension = Objects.requireNonNull(dimension);
        this.host = Objects.requireNonNull(host);
        this.port = port;
        this.secret = secret;
        this.mapper = Objects.requireNonNull(mapper);
        this.source = Objects.requireNonNull(source);
    }

    public void start() {
        if (running) return;
        running = true;
        worker = new Thread(this::loop, "servermesh-demo-native-" + shardId);
        worker.setDaemon(true);
        worker.start();
    }

    private void loop() {
        while (running) {
            try (Socket socket = MeshTls.connect(host, port)) {
                active = socket;
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(10000);
                DataInputStream input = new DataInputStream(socket.getInputStream());
                DataOutputStream output = new DataOutputStream(socket.getOutputStream());
                NativeChunkDataProtocol.clientHandshake(input, output, shardId, secret);
                socket.setSoTimeout(0);
                System.out.printf("[demo-node] mTLS native chunks connected shard=%s%n", shardId);
                while (running && !socket.isClosed()) {
                    NativeChunkDataProtocol.Request request = NativeChunkDataProtocol.readRequest(input);
                    if (!dimension.equals(request.dimension())) {
                        NativeChunkDataProtocol.writeResponse(output, request.id(), null, "wrong dimension");
                    } else {
                        try {
                            ChunkSnapshot snapshot = source.load(request.chunkX(), request.chunkZ());
                            byte[] encoded = ChunkSnapshotBinaryCodec.encode(snapshot, mapper);
                            NativeChunkDataProtocol.writeResponse(output, request.id(), encoded, null);
                        } catch (Exception e) {
                            NativeChunkDataProtocol.writeResponse(output, request.id(), null,
                                    "demo chunk capture failed: " + e.getClass().getSimpleName());
                        }
                    }
                    output.flush();
                }
            } catch (Exception e) {
                if (running) {
                    System.err.printf("[demo-node] native mTLS disconnected shard=%s: %s%n",
                            shardId, e.getMessage());
                }
            } finally {
                active = null;
            }
            if (running) {
                try { Thread.sleep(1000L); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    @Override public void close() {
        running = false;
        Socket connection = active;
        if (connection != null) {
            try { connection.close(); } catch (IOException ignored) {}
        }
        if (worker != null) worker.interrupt();
    }
}
