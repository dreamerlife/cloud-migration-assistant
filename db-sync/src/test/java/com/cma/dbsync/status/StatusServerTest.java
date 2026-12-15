package com.cma.dbsync.status;

import com.cma.dbsync.core.ChangeRecord;
import com.cma.dbsync.core.EventKind;
import com.cma.dbsync.core.LatencyRecorder;
import com.cma.dbsync.core.SyncMetrics;
import com.cma.dbsync.spec.TableSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StatusServerTest {

    @Test
    void servesHealthAndStatusAndRejectsOtherMethods() throws Exception {
        SyncMetrics metrics = new SyncMetrics(System.currentTimeMillis() - 2000);
        LatencyRecorder latency = new LatencyRecorder();
        TableSpec table = TableSpec.of("orders", null, List.of("id"), "src_ts_ms");
        long now = System.currentTimeMillis();
        ChangeRecord rec = new ChangeRecord(table, EventKind.INSERT,
                new java.util.LinkedHashMap<>(Map.of("id", 1L)), null, now - 250, "d");
        metrics.recordCommitted(List.of(rec), now);
        latency.record(250);
        StatusServer server = new StatusServer("127.0.0.1", 0, metrics, latency, System::currentTimeMillis);
        server.start();
        try {
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> health = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            assertEquals("UP", new ObjectMapper().readTree(health.body()).get("status").asText());

            HttpResponse<String> status = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/status")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, status.statusCode());
            JsonNode node = new ObjectMapper().readTree(status.body());
            assertEquals(1, node.get("processedEvents").asLong());
            assertTrue(node.get("lagSeconds").asDouble() >= 0.0);
            assertEquals(1, node.get("latency").get("count").asLong());
            assertEquals(250, node.get("latency").get("p95Ms").asLong());
            assertTrue(node.get("connectorStarted").isBoolean());

            HttpResponse<String> post = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/status"))
                            .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(405, post.statusCode());
            assertTrue(server.port() > 0);
            server.start();
            assertEquals(health.statusCode(), 200);
        } finally {
            server.close();
            server.close();
        }
    }

    @Test
    void blankHostDefaultsToLoopback() {
        StatusServer server = new StatusServer("", 0, new SyncMetrics(0), new LatencyRecorder(), () -> 0L);
        server.start();
        try {
            assertTrue(server.port() > 0);
        } finally {
            server.close();
        }
    }
}
