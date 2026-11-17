package com.servermesh.node.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

public final class MeshHttpServer {
    public interface Handler {
    public void handle(Context ctx) throws Exception;
    }

    public static final class Context {
        private final HttpExchange exchange;
        private final ObjectMapper mapper;
        private final String body;

        private Context(HttpExchange exchange, ObjectMapper mapper, String body) {
            this.exchange = exchange;
            this.mapper = mapper;
            this.body = body;
        }

    public String body() {
            return body;
        }

        public <T> T jsonBody(Class<T> type) throws IOException {
            return mapper.readValue(body, type);
        }

    public void json(Object value) throws IOException {
            byte[] bytes = mapper.writeValueAsBytes(value);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }

    public void jsonStatus(int status, Object value) throws IOException {
            byte[] bytes = mapper.writeValueAsBytes(value);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    private final HttpServer server;
    private final ObjectMapper mapper;
    private final Map<String, Handler> postHandlers = new HashMap<>();
    private final Map<String, Handler> getHandlers = new HashMap<>();

    public MeshHttpServer(InetSocketAddress address, ObjectMapper mapper) throws IOException {
        this.mapper = mapper;
        this.server = HttpServer.create(address, 0);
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

    private void dispatch(HttpExchange exchange) throws IOException {
        try {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            Map<String, Handler> handlers = "GET".equalsIgnoreCase(method) ? getHandlers : postHandlers;
            Handler handler = handlers.get(path);
            if (handler == null) {
                writeText(exchange, 404, "not found");
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            handler.handle(new Context(exchange, mapper, body));
        } catch (Throwable t) {
            t.printStackTrace();
            writeText(exchange, 500, t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            exchange.close();
        }
    }

    private static void writeText(HttpExchange exchange, int status, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}