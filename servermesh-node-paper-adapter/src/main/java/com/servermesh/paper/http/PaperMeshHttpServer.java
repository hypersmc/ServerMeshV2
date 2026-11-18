package com.servermesh.paper.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.ChunkSnapshotBinaryCodec;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PaperMeshHttpServer {
    public interface Handler {
    public void handle(Context ctx) throws Exception;
    }

    public static final class Context {
        private final HttpExchange exchange;
        private final ObjectMapper mapper;
        private final String body;
        private boolean responded;

        private Context(HttpExchange exchange, ObjectMapper mapper, String body) {
            this.exchange = exchange;
            this.mapper = mapper;
            this.body = body;
        }

    public boolean responded() {
            return responded;
        }

        public <T> T jsonBody(Class<T> type) throws IOException {
            return mapper.readValue(body, type);
        }

    /** Encode after the Paper main-thread capture, on this HTTP worker. */
    public void binaryChunkSnapshot(ChunkSnapshot snapshot) throws IOException {
        byte[] bytes = ChunkSnapshotBinaryCodec.encode(snapshot, mapper);
        exchange.getResponseHeaders().set("Content-Type", ChunkSnapshotBinaryCodec.CONTENT_TYPE);
        responded = true;
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    public void json(Object value) throws IOException {
            jsonStatus(200, value);
        }

    public void jsonStatus(int status, Object value) throws IOException {
            byte[] bytes = mapper.writeValueAsBytes(value);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            responded = true;
            // Use chunked responses instead of a fixed Content-Length. Paper chunk snapshots can
            // take long enough that the gateway may time out and close the socket while the
            // Paper-side handler is still serializing. With a fixed length, the JDK HTTP server
            // then logs noisy "insufficient bytes written to stream" suppressed exceptions.
            exchange.sendResponseHeaders(status, 0);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private final HttpServer server;
    private final ExecutorService executor;
    private final ObjectMapper mapper;
    private final Map<String, Handler> getHandlers = new HashMap<>();
    private final Map<String, Handler> postHandlers = new HashMap<>();

    public PaperMeshHttpServer(InetSocketAddress address, ObjectMapper mapper) throws IOException {
        this.mapper = mapper;
        this.server = HttpServer.create(address, 0);
        this.executor = Executors.newFixedThreadPool(8, runnable -> {
            Thread thread = new Thread(runnable, "servermesh-paper-http");
            thread.setDaemon(true);
            return thread;
        });
        this.server.setExecutor(executor);
        this.server.createContext("/", this::dispatch);
    }

    public void get(String path, Handler handler) {
        getHandlers.put(path, handler);
    }

    public void post(String path, Handler handler) {
        postHandlers.put(path, handler);
    }

    public void start() {
        server.start();
    }

    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    private void dispatch(HttpExchange exchange) throws IOException {
        Context context = null;
        try {
            Map<String, Handler> handlers = "GET".equalsIgnoreCase(exchange.getRequestMethod()) ? getHandlers : postHandlers;
            Handler handler = handlers.get(exchange.getRequestURI().getPath());
            if (handler == null) {
                writeText(exchange, 404, "not found");
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            context = new Context(exchange, mapper, body);
            handler.handle(context);
        } catch (Throwable t) {
            if (context != null && context.responded()) {
                String path = exchange.getRequestURI().getPath();
                // Health probes may be abandoned by the gateway after timeout during local tests.
                // That should not spam Paper's console; the gateway has its own missed-probe log.
                if ("GET".equalsIgnoreCase(exchange.getRequestMethod()) && "/health".equals(path) && t instanceof IOException) {
                    return;
                }
                System.err.printf("[ServerMeshPaperAdapter] response write failed for %s %s: %s: %s%n",
                        exchange.getRequestMethod(),
                        path,
                        t.getClass().getSimpleName(),
                        t.getMessage());
                return;
            }
            System.err.printf("[ServerMeshPaperAdapter] request failed for %s %s: %s: %s%n",
                    exchange.getRequestMethod(),
                    exchange.getRequestURI().getPath(),
                    t.getClass().getSimpleName(),
                    t.getMessage());
            writeText(exchange, 500, t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            exchange.close();
        }
    }

    private static void writeText(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, 0);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}