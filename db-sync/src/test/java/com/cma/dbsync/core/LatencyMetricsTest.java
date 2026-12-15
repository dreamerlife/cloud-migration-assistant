package com.cma.dbsync.core;

import com.cma.dbsync.engine.SyncException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LatencyMetricsTest {

    @Test
    void percentilesAreExactForIntegerMilliseconds() {
        LatencyRecorder r = new LatencyRecorder();
        assertEquals(0, r.snapshot().count());
        assertEquals(0, r.percentile(0.5));
        for (int i = 1; i <= 100; i++) {
            r.record(i);
        }
        LatencySnapshot s = r.snapshot();
        assertEquals(100, s.count());
        assertEquals(1, s.minMs());
        assertEquals(100, s.maxMs());
        assertEquals(50, s.p50Ms());
        assertEquals(95, s.p95Ms());
        assertEquals(99, s.p99Ms());
        assertEquals(50.5, s.meanMs(), 0.0001);
        assertEquals(5050, s.sumMs());
        assertEquals(100, s.histogram().size());
        assertEquals(1L, s.histogram().get("100"));
        assertEquals(0, r.percentile(0.0));
        assertEquals(100, r.percentile(1.0));
        r.record(-5);
        assertEquals(0, r.snapshot().minMs());
        r.record(70_000);
        LatencySnapshot overflow = r.snapshot();
        assertEquals(102, overflow.count());
        assertEquals(70_000, overflow.maxMs());
        assertEquals(100, overflow.p99Ms());
        assertEquals(1L, overflow.histogram().get(String.valueOf(LatencyRecorder.MAX_BUCKET_MS)));
    }

    @Test
    void saveLoadMergeAcrossRestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("sub/stats.json");
        LatencyRecorder r1 = new LatencyRecorder();
        r1.record(10);
        r1.record(20);
        r1.record(30);
        r1.save(file);
        assertTrue(Files.exists(file));
        assertTrue(Files.readString(file).contains("\"p50Ms\" : 20"));

        LatencyRecorder r2 = new LatencyRecorder();
        r2.load(dir.resolve("nonexistent.json"));
        r2.load(file);
        r2.record(40);
        r2.record(50);
        LatencySnapshot merged = r2.snapshot();
        assertEquals(5, merged.count());
        assertEquals(10, merged.minMs());
        assertEquals(50, merged.maxMs());
        assertEquals(30, merged.p50Ms());
        assertEquals(50, merged.p95Ms());
        assertEquals(50, merged.p99Ms());
        assertEquals(150, merged.sumMs());

        LatencyRecorder r3 = new LatencyRecorder();
        r3.merge(merged);
        r3.merge(null);
        r3.merge(new LatencySnapshot(0, 0, 0, 0, 0, 0, 0, 0, Map.of()));
        assertEquals(5, r3.snapshot().count());
        r3.save(null);
        r3.load(null);
    }

    @Test
    void metricsCountersAndStatusSnapshot() {
        SyncMetrics m = new SyncMetrics(1_000L);
        assertEquals(0.0, SyncMetrics.computeLagSeconds(5_000L, 0));
        assertEquals(0.0, SyncMetrics.computeLagSeconds(5_000L, 9_000L));
        assertEquals(2.5, SyncMetrics.computeLagSeconds(5_000L, 2_500L));
        assertEquals(0.0, m.lagSeconds(3_500L));

        TableSpecHolder h = new TableSpecHolder();
        ChangeRecord c1 = new ChangeRecord(h.table, EventKind.INSERT, Map.of("id", 1L), null, 1_000L, "d");
        ChangeRecord c2 = new ChangeRecord(h.table, EventKind.UPDATE, Map.of("id", 2L), null, 2_000L, "d");
        ChangeRecord c3 = new ChangeRecord(h.table, EventKind.UPDATE, Map.of("id", 3L), null, 1_500L, "d");
        ChangeRecord c4 = new ChangeRecord(h.table, EventKind.DELETE, null, Map.of("id", 4L), 3_000L, "d");
        m.recordCommitted(List.of(c1, c2, c3), 4_000L);
        m.recordCommitted(List.of(c4), 5_000L);
        assertEquals(4, m.processedEvents());
        assertEquals(2, m.committedBatches());
        assertEquals(3_000L, m.lastSourceTsMs());
        assertEquals(0.5, m.lagSeconds(3_500L));

        m.recordIgnored(EventKind.DDL);
        m.recordIgnored(EventKind.DDL);
        m.recordIgnored(EventKind.TRUNCATE);
        m.recordIgnored(EventKind.TOMBSTONE);
        m.recordIgnored(EventKind.UNKNOWN);
        assertEquals(2, m.ignoredDdlEvents());
        assertEquals(1, m.ignoredTruncateEvents());
        m.markConnectorStarted();
        m.markStreamingStarted();
        m.setState("RUNNING");

        LatencyRecorder lr = new LatencyRecorder();
        lr.record(25);
        Map<String, Object> snap = m.snapshot(3_500L, lr.snapshot());
        assertEquals("RUNNING", snap.get("status"));
        assertEquals(0.5, snap.get("lagSeconds"));
        assertEquals(3_000L, snap.get("lastSourceTsMs"));
        assertEquals(5_000L, snap.get("lastVisibleTsMs"));
        assertEquals(4L, snap.get("processedEvents"));
        assertEquals(2L, snap.get("committedBatches"));
        assertEquals(true, snap.get("connectorStarted"));
        assertEquals(true, snap.get("streamingStarted"));
        assertEquals(2L, snap.get("ignoredDdlEvents"));
        assertEquals(1L, snap.get("ignoredTruncateEvents"));
        assertEquals(1L, snap.get("ignoredTombstones"));
        assertEquals(1L, snap.get("ignoredUnknownEvents"));
        assertEquals(false, snap.containsKey("lastError"));
        @SuppressWarnings("unchecked")
        Map<String, Long> ops = (Map<String, Long>) snap.get("eventsByOp");
        assertEquals(1L, ops.get("insert"));
        assertEquals(2L, ops.get("update"));
        assertEquals(1L, ops.get("delete"));
        @SuppressWarnings("unchecked")
        Map<String, Object> lat = (Map<String, Object>) snap.get("latency");
        assertEquals(1L, lat.get("count"));
        assertEquals(25L, lat.get("p95Ms"));
        m.setLastError("boom");
        assertEquals("boom", m.snapshot(3_500L, lr.snapshot()).get("lastError"));
        Map<String, Object> noLatency = m.snapshot(3_500L, null);
        assertFalse(noLatency.containsKey("latency"));
    }

    @Test
    void ddlExceptionAndBatchingEdgeCases() {
        DdlEventException e = new DdlEventException("ddl");
        assertEquals("ddl", e.getMessage());
        SyncException se = new SyncException("x");
        assertEquals("x", se.getMessage());
        SyncException se2 = new SyncException("y", e);
        assertEquals(e, se2.getCause());
        assertEquals(List.of(EventKind.INSERT, EventKind.UPDATE, EventKind.DELETE, EventKind.READ), List.of(
                EventKind.fromOp("c"), EventKind.fromOp("u"), EventKind.fromOp("d"), EventKind.fromOp("r")));
        assertEquals(EventKind.TRUNCATE, EventKind.fromOp("t"));
        assertEquals(EventKind.UNKNOWN, EventKind.fromOp(null));
        assertEquals(EventKind.UNKNOWN, EventKind.fromOp("x"));
        assertEquals(EventKind.INSERT, EventKind.fromOp("create"));
        assertEquals(EventKind.INSERT, EventKind.fromOp("CREATE"));
        assertEquals(EventKind.UPDATE, EventKind.fromOp("update"));
        assertEquals(EventKind.DELETE, EventKind.fromOp("delete"));
    }

    private static final class TableSpecHolder {
        final com.cma.dbsync.spec.TableSpec table = com.cma.dbsync.spec.TableSpec.of("orders", null,
                List.of("id"), null);
    }

}