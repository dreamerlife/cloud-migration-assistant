package com.cma.dbsync.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Records per-change latency (source commit timestamp -> target visibility timestamp) and computes
 * P50/P95/P99. Resolution is 1 ms up to {@link #MAX_BUCKET_MS}; larger values fall into the last bucket
 * while min/max retain exact values.
 */
public final class LatencyRecorder {

    public static final int MAX_BUCKET_MS = 60_000;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final long[] buckets = new long[MAX_BUCKET_MS + 1];
    private long count;
    private long sumMs;
    private long minMs = Long.MAX_VALUE;
    private long maxMs;

    public synchronized void record(long latencyMs) {
        long clamped = Math.max(0L, latencyMs);
        int bucket = (int) Math.min(clamped, MAX_BUCKET_MS);
        buckets[bucket]++;
        count++;
        sumMs += clamped;
        if (clamped < minMs) {
            minMs = clamped;
        }
        if (clamped > maxMs) {
            maxMs = clamped;
        }
    }

    public synchronized long count() {
        return count;
    }

    public synchronized LatencySnapshot snapshot() {
        long p50 = percentileLocked(0.50);
        long p95 = percentileLocked(0.95);
        long p99 = percentileLocked(0.99);
        Map<String, Long> hist = new LinkedHashMap<>();
        for (int i = 0; i <= MAX_BUCKET_MS; i++) {
            if (buckets[i] > 0) {
                hist.put(Integer.toString(i), buckets[i]);
            }
        }
        return new LatencySnapshot(count, count == 0 ? 0 : minMs, count == 0 ? 0 : maxMs,
                count == 0 ? 0.0 : (double) sumMs / count, p50, p95, p99, sumMs, hist);
    }

    public synchronized long percentile(double quantile) {
        return percentileLocked(quantile);
    }

    private long percentileLocked(double quantile) {
        if (count == 0) {
            return 0;
        }
        if (quantile <= 0.0) {
            return 0;
        }
        double q = Math.min(1.0, quantile);
        long rank = (long) Math.ceil(q * count - 1e-9);
        if (rank < 1) {
            rank = 1;
        }
        long cumulative = 0;
        for (int i = 0; i <= MAX_BUCKET_MS; i++) {
            cumulative += buckets[i];
            if (cumulative >= rank) {
                return i;
            }
        }
        return MAX_BUCKET_MS;
    }

    /** Merges another snapshot (e.g., from a previous run before a restart). */
    public synchronized void merge(LatencySnapshot other) {
        if (other == null || other.count() <= 0) {
            return;
        }
        count += other.count();
        sumMs += other.sumMs();
        minMs = Math.min(minMs, other.minMs());
        maxMs = Math.max(maxMs, other.maxMs());
        if (other.histogram() != null) {
            for (Map.Entry<String, Long> e : other.histogram().entrySet()) {
                int idx;
                try {
                    idx = Integer.parseInt(e.getKey());
                } catch (NumberFormatException ex) {
                    continue;
                }
                if (idx < 0 || idx > MAX_BUCKET_MS || e.getValue() == null || e.getValue() <= 0) {
                    continue;
                }
                buckets[idx] += e.getValue();
            }
        }
    }

    public synchronized void load(Path file) {
        if (file == null || !Files.exists(file)) {
            return;
        }
        try {
            JsonNode node = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
            if (node == null || !node.isObject()) {
                return;
            }
            LatencySnapshot snap = new LatencySnapshot(
                    node.path("count").asLong(0),
                    node.path("minMs").asLong(0),
                    node.path("maxMs").asLong(0),
                    node.path("meanMs").asDouble(0),
                    node.path("p50Ms").asLong(0),
                    node.path("p95Ms").asLong(0),
                    node.path("p99Ms").asLong(0),
                    node.path("sumMs").asLong(0),
                    null);
            count += snap.count();
            sumMs += snap.sumMs();
            if (snap.count() > 0) {
                minMs = Math.min(minMs, snap.minMs());
                maxMs = Math.max(maxMs, snap.maxMs());
            }
            JsonNode hist = node.path("histogram");
            if (hist.isObject()) {
                var it = hist.fields();
                while (it.hasNext()) {
                    var e = it.next();
                    try {
                        int idx = Integer.parseInt(e.getKey());
                        if (idx >= 0 && idx <= MAX_BUCKET_MS) {
                            buckets[idx] += e.getValue().asLong(0);
                        }
                    } catch (NumberFormatException ignored) {
                        // skip malformed bucket
                    }
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("failed to load latency stats " + file + ": " + e.getMessage(), e);
        }
    }

    public synchronized void save(Path file) {
        if (file == null) {
            return;
        }
        try {
            if (file.toAbsolutePath().getParent() != null) {
                Files.createDirectories(file.toAbsolutePath().getParent());
            }
            LatencySnapshot s = snapshot();
            ObjectNode root = MAPPER.createObjectNode();
            root.put("count", s.count());
            root.put("minMs", s.minMs());
            root.put("maxMs", s.maxMs());
            root.put("meanMs", s.meanMs());
            root.put("p50Ms", s.p50Ms());
            root.put("p95Ms", s.p95Ms());
            root.put("p99Ms", s.p99Ms());
            root.put("sumMs", s.sumMs());
            ObjectNode hist = root.putObject("histogram");
            s.histogram().forEach(hist::put);
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n",
                    StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("failed to save latency stats " + file + ": " + e.getMessage(), e);
        }
    }
}
