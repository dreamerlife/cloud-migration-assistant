package com.cma.dbsync.engine;

import com.cma.dbsync.core.ChangeRecord;
import com.cma.dbsync.core.DdlEventException;
import com.cma.dbsync.core.DebeziumEventParser;
import com.cma.dbsync.core.EventKind;
import com.cma.dbsync.core.ParsedEvent;
import com.cma.dbsync.core.SyncMetrics;
import com.cma.dbsync.spec.DdlPolicy;
import io.debezium.engine.ChangeEvent;
import io.debezium.engine.DebeziumEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Debezium ChangeConsumer: applies DML changes to the target in event order and only marks offsets
 * processed after the target transaction commits (at-least-once + idempotent by primary key).
 */
public final class SyncChangeConsumer implements DebeziumEngine.ChangeConsumer<ChangeEvent<String, String>> {

    private static final Logger LOGGER = LoggerFactory.getLogger(SyncChangeConsumer.class);

    private final DebeziumEventParser parser;
    private final ChangeApplier applier;
    private final SyncMetrics metrics;
    private final DdlPolicy ddlPolicy;

    public SyncChangeConsumer(DebeziumEventParser parser, ChangeApplier applier, SyncMetrics metrics, DdlPolicy ddlPolicy) {
        this.parser = parser;
        this.applier = applier;
        this.metrics = metrics;
        this.ddlPolicy = ddlPolicy;
    }

    @Override
    public void handleBatch(List<ChangeEvent<String, String>> records,
                            DebeziumEngine.RecordCommitter<ChangeEvent<String, String>> committer)
            throws InterruptedException {
        long now = System.currentTimeMillis();
        List<ChangeRecord> changes = new ArrayList<>();
        for (ChangeEvent<String, String> event : records) {
            ParsedEvent parsed = parser.parse(event.key(), event.value(), event.destination(), now);
            switch (parsed.kind()) {
                case INSERT, UPDATE, DELETE, READ -> changes.add(parsed.change());
                case DDL, TRUNCATE -> handleDdl(parsed);
                case TOMBSTONE, UNKNOWN -> metrics.recordIgnored(parsed.kind());
            }
        }
        if (!changes.isEmpty()) {
            applier.apply(changes);
        }
        for (ChangeEvent<String, String> event : records) {
            committer.markProcessed(event);
        }
        committer.markBatchFinished();
    }

    private void handleDdl(ParsedEvent parsed) {
        if (ddlPolicy == DdlPolicy.FAIL) {
            throw new DdlEventException("DDL/TRUNCATE event encountered with ddlPolicy=FAIL: " + parsed.ddlStatement());
        }
        LOGGER.warn("Ignoring {} event (homogeneous DML validation scope): {}", parsed.kind(), parsed.ddlStatement());
        metrics.recordIgnored(parsed.kind());
    }

    @Override
    public boolean supportsTombstoneEvents() {
        return true;
    }

    public List<EventKind> supportedDmlKinds() {
        return List.of(EventKind.INSERT, EventKind.UPDATE, EventKind.DELETE, EventKind.READ);
    }
}
