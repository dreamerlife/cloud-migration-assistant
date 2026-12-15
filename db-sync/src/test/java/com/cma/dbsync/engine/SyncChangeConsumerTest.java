package com.cma.dbsync.engine;

import com.cma.dbsync.core.ChangeRecord;
import com.cma.dbsync.core.DdlEventException;
import com.cma.dbsync.core.DebeziumEventParser;
import com.cma.dbsync.core.EventKind;
import com.cma.dbsync.core.LatencyRecorder;
import com.cma.dbsync.core.SyncMetrics;
import com.cma.dbsync.core.TableRouter;
import com.cma.dbsync.spec.DdlPolicy;
import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.util.TestSpecs;
import io.debezium.engine.ChangeEvent;
import io.debezium.engine.DebeziumEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyncChangeConsumerTest {

    private record FakeEvent(String key, String value, String destination) implements ChangeEvent<String, String> {
        @Override
        public Integer partition() {
            return 0;
        }
    }

    private static class FakeCommitter implements DebeziumEngine.RecordCommitter<ChangeEvent<String, String>> {
        final List<ChangeEvent<String, String>> processed = new ArrayList<>();
        int batchesFinished;
        int failAtMarkProcessed = -1;

        @Override
        public void markProcessed(ChangeEvent<String, String> record) throws InterruptedException {
            if (failAtMarkProcessed >= 0 && processed.size() == failAtMarkProcessed) {
                throw new InterruptedException("stop");
            }
            processed.add(record);
        }

        @Override
        public void markBatchFinished() {
            batchesFinished++;
        }

        @Override
        public void markProcessed(ChangeEvent<String, String> record, DebeziumEngine.Offsets sourceOffsets) throws InterruptedException {
            markProcessed(record);
        }

        @Override
        public DebeziumEngine.Offsets buildOffsets() {
            return new DebeziumEngine.Offsets() {
                @Override
                public void set(String key, Object value) {
                }
            };
        }
    }

    private static SyncChangeConsumer consumer(SyncSpec spec, List<ChangeRecord> applied, SyncMetrics metrics,
                                               DdlPolicy policy) {
        TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(), spec.topicPrefix());
        DebeziumEventParser parser = new DebeziumEventParser(router, spec);
        ChangeApplier applier = changes -> applied.addAll(changes);
        return new SyncChangeConsumer(parser, applier, metrics, policy);
    }

    @Test
    void appliesDmlInOrderAndCommitsOffsetsAfterApply(@TempDir Path dir) throws Exception {
        SyncSpec spec = TestSpecs.mysql(dir);
        List<ChangeRecord> applied = new ArrayList<>();
        SyncMetrics metrics = new SyncMetrics(0);
        List<String> callOrder = new ArrayList<>();
        ChangeApplier trackedApplier = changes -> {
            callOrder.add("apply");
            applied.addAll(changes);
        };
        TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(), spec.topicPrefix());
        SyncChangeConsumer consumer = new SyncChangeConsumer(new DebeziumEventParser(router, spec), trackedApplier, metrics, DdlPolicy.IGNORE);
        FakeCommitter committer = new FakeCommitter() {
            @Override
            public void markBatchFinished() {
                callOrder.add("markBatchFinished");
                super.markBatchFinished();
            }
        };
        FakeEvent insert = new FakeEvent("{\"id\":1}",
                "{\"after\":{\"id\":1,\"note\":\"a\",\"src_ts_ms\":100},\"source\":{\"db\":\"srcdb\",\"table\":\"orders\",\"ts_ms\":90},\"op\":\"c\"}",
                "cma.srcdb.orders");
        FakeEvent update = new FakeEvent("{\"id\":2}",
                "{\"after\":{\"id\":2,\"note\":\"b\",\"src_ts_ms\":110},\"source\":{\"db\":\"srcdb\",\"table\":\"orders\",\"ts_ms\":90},\"op\":\"u\"}",
                "cma.srcdb.orders");
        FakeEvent delete = new FakeEvent("{\"id\":1}",
                "{\"before\":{\"id\":1},\"source\":{\"db\":\"srcdb\",\"table\":\"orders\",\"ts_ms\":120},\"op\":\"d\"}",
                "cma.srcdb.orders");
        consumer.handleBatch(List.of(insert, update, delete), committer);
        assertEquals(3, applied.size());
        assertEquals(EventKind.INSERT, applied.get(0).operation());
        assertEquals(EventKind.UPDATE, applied.get(1).operation());
        assertEquals(EventKind.DELETE, applied.get(2).operation());
        assertEquals(List.of("apply", "markBatchFinished"), callOrder);
        assertEquals(3, committer.processed.size());
        assertEquals(1, committer.batchesFinished);
        assertTrue(consumer.supportsTombstoneEvents());
        assertEquals(4, consumer.supportedDmlKinds().size());
    }

    @Test
    void ignoresDdlTombstonesAndHeartbeatsUnderIgnorePolicy(@TempDir Path dir) throws Exception {
        SyncSpec spec = TestSpecs.mysql(dir);
        List<ChangeRecord> applied = new ArrayList<>();
        SyncMetrics metrics = new SyncMetrics(0);
        SyncChangeConsumer consumer = consumer(spec, applied, metrics, DdlPolicy.IGNORE);
        FakeCommitter committer = new FakeCommitter();
        FakeEvent ddl = new FakeEvent("{}", "{\"ddl\":\"ALTER TABLE orders ADD COLUMN x INT\",\"tableChanges\":[]}", "cma");
        FakeEvent tombstone = new FakeEvent("{\"id\":1}", null, "cma.srcdb.orders");
        FakeEvent heartbeat = new FakeEvent(null, "{\"noop\":true}", "cma");
        FakeEvent truncate = new FakeEvent("{}", "{\"op\":\"t\",\"ddl\":\"TRUNCATE orders\"}", "cma");
        consumer.handleBatch(List.of(ddl, tombstone, heartbeat, truncate), committer);
        assertTrue(applied.isEmpty());
        assertEquals(1, metrics.ignoredDdlEvents());
        assertEquals(1, metrics.ignoredTruncateEvents());
        assertEquals(4, committer.processed.size());
        assertEquals(1, committer.batchesFinished);
        consumer.handleBatch(List.of(), committer);
        assertEquals(2, committer.batchesFinished);
    }

    @Test
    void failsOnDdlUnderFailPolicy(@TempDir Path dir) throws Exception {
        SyncSpec spec = TestSpecs.mysql(dir);
        List<ChangeRecord> applied = new ArrayList<>();
        SyncMetrics metrics = new SyncMetrics(0);
        SyncChangeConsumer consumer = consumer(spec, applied, metrics, DdlPolicy.FAIL);
        FakeCommitter committer = new FakeCommitter();
        FakeEvent ddl = new FakeEvent("{}", "{\"ddl\":\"DROP TABLE orders\"}", "cma");
        assertThrows(DdlEventException.class, () -> consumer.handleBatch(List.of(ddl), committer));
        assertTrue(applied.isEmpty());
        assertEquals(0, committer.processed.size());
        assertEquals(0, committer.batchesFinished);
    }

    @Test
    void applyFailureDoesNotCommitOffsets(@TempDir Path dir) throws Exception {
        SyncSpec spec = TestSpecs.mysql(dir);
        SyncMetrics metrics = new SyncMetrics(0);
        TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(), spec.topicPrefix());
        ChangeApplier failing = changes -> {
            throw new SyncException("target down");
        };
        SyncChangeConsumer consumer = new SyncChangeConsumer(new DebeziumEventParser(router, spec), failing, metrics, DdlPolicy.IGNORE);
        FakeCommitter committer = new FakeCommitter();
        FakeEvent insert = new FakeEvent("{\"id\":1}",
                "{\"after\":{\"id\":1,\"src_ts_ms\":100},\"source\":{\"db\":\"srcdb\",\"table\":\"orders\",\"ts_ms\":90},\"op\":\"c\"}",
                "cma.srcdb.orders");
        assertThrows(SyncException.class, () -> consumer.handleBatch(List.of(insert), committer));
        assertEquals(0, committer.processed.size());
        assertEquals(0, committer.batchesFinished);
    }

    @Test
    void interruptedOffsetCommitPropagates(@TempDir Path dir) throws Exception {
        SyncSpec spec = TestSpecs.mysql(dir);
        SyncMetrics metrics = new SyncMetrics(0);
        TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(), spec.topicPrefix());
        SyncChangeConsumer consumer = new SyncChangeConsumer(new DebeziumEventParser(router, spec), changes -> { }, metrics, DdlPolicy.IGNORE);
        FakeCommitter committer = new FakeCommitter();
        committer.failAtMarkProcessed = 0;
        FakeEvent insert = new FakeEvent("{\"id\":1}",
                "{\"after\":{\"id\":1,\"src_ts_ms\":100},\"source\":{\"db\":\"srcdb\",\"table\":\"orders\",\"ts_ms\":90},\"op\":\"c\"}",
                "cma.srcdb.orders");
        assertThrows(InterruptedException.class, () -> consumer.handleBatch(List.of(insert), committer));
    }
}
