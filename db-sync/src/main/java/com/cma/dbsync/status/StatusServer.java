package com.cma.dbsync.status;

import com.cma.dbsync.core.LatencyRecorder;
import com.cma.dbsync.core.SyncMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Minimal HTTP endpoint exposing incremental lag for the migration node:
 * GET /health -> {"status":"UP"}, GET /status -> lag + counters + latency summary.
 */
public final class StatusServer implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(StatusServer.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String host;
    private final int requestedPort;
    private final SyncMetrics metrics;
    private final LatencyRecorder latency;
    private final LongSupplier clock;
    private HttpServer server;

    public StatusServer(String host, int port, SyncMetrics metrics, LatencyRecorder latency, LongSupplier clock) {
        this.host = host == null || host.isBlank() ? "127.0.0.1" : host;
        this.requestedPort = port;
        this.metrics = metrics;
        this.latency = latency;
        this.clock = clock;
    }

    public synchronized void start() {
        if (server != null) {
            return;
        }
        try {
            server = HttpServer.create(new InetSocketAddress(host, requestedPort), 0);
            server.createContext("/health", ex -> respond(ex, 200, Map.of("status", "UP")));
            server.createContext("/status", ex -> {
                Map<String, Object> status = metrics.snapshot(clock.getAsLong(), latency.snapshot());
                respond(ex, 200, status);
            });
            server.start();
            LOGGER.info("status server listening on http://{}:{}/status", host, port());
        } catch (IOException e) {
            throw new IllegalStateException("failed to start status server on " + host + ":" + requestedPort, e);
        }
    }

    public int port() {
        return server == null ? requestedPort : server.getAddress().getPort();
    }

    private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
        try (exchange) {
            if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
                byte[] bytes = "{\"error\":\"method not allowed\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
                exchange.sendResponseHeaders(405, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }
            byte[] bytes = MAPPER.writeValueAsBytes(body);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    @Override
    public synchronized void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }
}
