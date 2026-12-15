package com.cma.dbsync.core;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/** Runtime counters and lag tracking exposed through the status endpoint. */
public final class SyncMetrics {

    private final long startedAtMs;
    private final AtomicLong processedEvents = new AtomicLong();
    private final AtomicLong committedBatches = new AtomicLong();
    private final AtomicLong lastSourceTsMs = new AtomicLong();
    private final AtomicLong lastVisibleTsMs = new AtomicLong();
    private final LongAdder ignoredDdlEvents = new LongAdder();
    private final LongAdder ignoredTruncateEvents = new LongAdder();
    private final LongAdder ignoredTombstones = new LongAdder();
    private final LongAdder ignoredUnknownEvents = new LongAdder();
    private final Map<EventKind, LongAdder> eventsByOp = new EnumMap<>(EventKind.class);
    private final AtomicBoolean connectorStarted = new AtomicBoolean();
    private final AtomicBoolean streamingStarted = new AtomicBoolean();
    private volatile String state = "STARTING";
    private volatile String lastError;

    public SyncMetrics(long startedAtMs) {
        this.startedAtMs = startedAtMs;
        for (EventKind k : EventKind.values()) {
            eventsByOp.put(k, new LongAdder());
        }
    }

    public void recordCommitted(List<ChangeRecord> changes, long visibleTsMs) {
        for (ChangeRecord c : changes) {
            processedEvents.incrementAndGet();
            eventsByOp.get(c.operation()).increment();
            long prev = lastSourceTsMs.get();
            while (c.sourceTsMs() > prev && !lastSourceTsMs.compareAndSet(prev, c.sourceTsMs())) {
                prev = lastSourceTsMs.get();
            }
        }
        committedBatches.incrementAndGet();
        long prevVisible = lastVisibleTsMs.get();
        while (visibleTsMs > prevVisible && !lastVisibleTsMs.compareAndSet(prevVisible, visibleTsMs)) {
            prevVisible = lastVisibleTsMs.get();
        }
    }

    public void recordIgnored(EventKind kind) {
        switch (kind) {
            case DDL -> ignoredDdlEvents.increment();
            case TRUNCATE -> ignoredTruncateEvents.increment();
            case TOMBSTONE -> ignoredTombstones.increment();
            default -> ignoredUnknownEvents.increment();
        }
    }

    public void markConnectorStarted() {
        connectorStarted.set(true);
    }

    public void markStreamingStarted() {
        streamingStarted.set(true);
    }

    public void setState(String state) {
        this.state = state;
    }

    public void setLastError(String error) {
        this.lastError = error;
    }

    public long processedEvents() {
        return processedEvents.get();
    }

    public long committedBatches() {
        return committedBatches.get();
    }

    public long lastSourceTsMs() {
        return lastSourceTsMs.get();
    }

    public long ignoredDdlEvents() {
        return ignoredDdlEvents.sum();
    }

    public long ignoredTruncateEvents() {
        return ignoredTruncateEvents.sum();
    }

    public static double computeLagSeconds(long nowMs, long lastSourceTsMs) {
        if (lastSourceTsMs <= 0) {
            return 0.0;
        }
        return Math.max(0L, nowMs - lastSourceTsMs) / 1000.0;
    }

    public double lagSeconds(long nowMs) {
        return computeLagSeconds(nowMs, lastSourceTsMs.get());
    }

    public Map<String, Object> snapshot(long nowMs, LatencySnapshot latency) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", state);
        out.put("lagSeconds", lagSeconds(nowMs));
        out.put("lastSourceTsMs", lastSourceTsMs.get());
        out.put("lastVisibleTsMs", lastVisibleTsMs.get());
        out.put("processedEvents", processedEvents.get());
        out.put("committedBatches", committedBatches.get());
        Map<String, Long> ops = new LinkedHashMap<>();
        for (Map.Entry<EventKind, LongAdder> e : eventsByOp.entrySet()) {
            ops.put(e.getKey().name().toLowerCase(), e.getValue().sum());
        }
        out.put("eventsByOp", ops);
        out.put("ignoredDdlEvents", ignoredDdlEvents.sum());
        out.put("ignoredTruncateEvents", ignoredTruncateEvents.sum());
        out.put("ignoredTombstones", ignoredTombstones.sum());
        out.put("ignoredUnknownEvents", ignoredUnknownEvents.sum());
        out.put("connectorStarted", connectorStarted.get());
        out.put("streamingStarted", streamingStarted.get());
        out.put("startedAtMs", startedAtMs);
        out.put("uptimeSeconds", Math.max(0L, nowMs - startedAtMs) / 1000.0);
        if (lastError != null) {
            out.put("lastError", lastError);
        }
        if (latency != null) {
            Map<String, Object> lat = new LinkedHashMap<>();
            lat.put("count", latency.count());
            lat.put("minMs", latency.minMs());
            lat.put("maxMs", latency.maxMs());
            lat.put("meanMs", latency.meanMs());
            lat.put("p50Ms", latency.p50Ms());
            lat.put("p95Ms", latency.p95Ms());
            lat.put("p99Ms", latency.p99Ms());
            out.put("latency", lat);
        }
        return out;
    }
}
