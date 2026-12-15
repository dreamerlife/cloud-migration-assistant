package com.cma.dbsync.engine;

import com.cma.dbsync.core.BatchPolicy;
import com.cma.dbsync.core.ChangeRecord;
import com.cma.dbsync.core.ColumnMetadata;
import com.cma.dbsync.core.LatencyRecorder;
import com.cma.dbsync.core.PlannedStatement;
import com.cma.dbsync.core.SqlPlanner;
import com.cma.dbsync.core.SyncMetrics;
import com.cma.dbsync.core.TableMetadata;
import com.cma.dbsync.core.TargetTable;
import com.cma.dbsync.core.ValueConverter;
import com.cma.dbsync.spec.DatabaseType;
import com.cma.dbsync.spec.SyncSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

/**
 * Applies changes in arrival/transaction order inside target transactions. Consecutive rows with the
 * same SQL are executed with JDBC addBatch/executeBatch; commit happens when {@link BatchPolicy}
 * decides (batch size or commit interval). Latency is recorded after each successful commit.
 */
public final class JdbcBatchApplier implements ChangeApplier {

    private static final Logger LOGGER = LoggerFactory.getLogger(JdbcBatchApplier.class);
    private static final int MAX_RETRIES = 3;

    private final DataSource dataSource;
    private final SyncSpec spec;
    private final BatchPolicy batchPolicy;
    private final SqlPlanner sqlPlanner;
    private final TargetMetadataRepository metadataRepository;
    private final LatencyRecorder latencyRecorder;
    private final SyncMetrics metrics;

    public JdbcBatchApplier(DataSource dataSource, SyncSpec spec, BatchPolicy batchPolicy, SqlPlanner sqlPlanner,
                            TargetMetadataRepository metadataRepository, LatencyRecorder latencyRecorder,
                            SyncMetrics metrics) {
        this.dataSource = dataSource;
        this.spec = spec;
        this.batchPolicy = batchPolicy;
        this.sqlPlanner = sqlPlanner;
        this.metadataRepository = metadataRepository;
        this.latencyRecorder = latencyRecorder;
        this.metrics = metrics;
    }

    @Override
    public void apply(List<ChangeRecord> changes) {
        if (changes == null || changes.isEmpty()) {
            return;
        }
        List<ChangeRecord> chunk = new ArrayList<>();
        long chunkStart = System.currentTimeMillis();
        for (ChangeRecord change : changes) {
            chunk.add(change);
            long now = System.currentTimeMillis();
            if (batchPolicy.shouldCommit(chunk.size(), now - chunkStart)) {
                applyChunk(chunk);
                chunk = new ArrayList<>();
                chunkStart = System.currentTimeMillis();
            }
        }
        if (!chunk.isEmpty()) {
            applyChunk(chunk);
        }
    }

    private void applyChunk(List<ChangeRecord> chunk) {
        RuntimeException last = null;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                applyChunkOnce(chunk);
                return;
            } catch (SQLException e) {
                if (!isTransient(e) || attempt == MAX_RETRIES) {
                    throw new SyncException("failed to apply " + chunk.size() + " changes to target", e);
                }
                last = new SyncException("transient target error, retrying", e);
                LOGGER.warn("Transient target SQL error (attempt {}/{}): {}", attempt, MAX_RETRIES, e.getMessage());
                try {
                    Thread.sleep(100L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new SyncException("interrupted while retrying target transaction", ie);
                }
            }
        }
        throw last;
    }

    private void applyChunkOnce(List<ChangeRecord> chunk) throws SQLException {
        long visibleTs;
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                executeStatements(connection, chunk);
                connection.commit();
                visibleTs = System.currentTimeMillis();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    e.addSuppressed(rollbackError);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(true);
                } catch (SQLException ignored) {
                    // connection is about to be returned to pool
                }
            }
        }
        for (ChangeRecord change : chunk) {
            latencyRecorder.record(visibleTs - change.sourceTsMs());
        }
        metrics.recordCommitted(chunk, visibleTs);
    }

    private void executeStatements(Connection connection, List<ChangeRecord> chunk) throws SQLException {
        String currentSql = null;
        PreparedStatement current = null;
        try {
            for (ChangeRecord change : chunk) {
                PlannedStatement planned = sqlPlanner.plan(change);
                if (current == null || !planned.sql().equals(currentSql)) {
                    if (current != null) {
                        current.executeBatch();
                        current.close();
                    }
                    currentSql = planned.sql();
                    current = connection.prepareStatement(currentSql);
                }
                TargetTable target = sqlPlanner.targetTable(change.table());
                TableMetadata metadata = metadataRepository.get(target);
                bindParameters(current, target.dialect(), metadata, planned);
                current.addBatch();
            }
            if (current != null) {
                current.executeBatch();
            }
        } finally {
            if (current != null) {
                try {
                    current.close();
                } catch (SQLException ignored) {
                    // already closed or connection broken
                }
            }
        }
    }

    private static void bindParameters(PreparedStatement ps, DatabaseType dialect, TableMetadata metadata,
                                       PlannedStatement planned) throws SQLException {
        List<String> cols = planned.parameterColumns();
        for (int i = 0; i < cols.size(); i++) {
            String col = cols.get(i);
            ColumnMetadata cm = metadata.column(col);
            if (cm == null) {
                throw new IllegalArgumentException("target table has no column '" + col + "'");
            }
            Object raw = planned.values().get(col);
            Object value = ValueConverter.convert(dialect, cm, raw);
            int idx = i + 1;
            if (value == null) {
                ps.setObject(idx, null, cm.jdbcType());
            } else if (dialect == DatabaseType.POSTGRESQL && isPgJson(cm)) {
                ps.setObject(idx, value, Types.OTHER);
            } else {
                ps.setObject(idx, value);
            }
        }
    }

    private static boolean isPgJson(ColumnMetadata cm) {
        String tn = cm.typeName() == null ? "" : cm.typeName().toLowerCase();
        return tn.equals("json") || tn.equals("jsonb");
    }

    private static boolean isTransient(SQLException e) {
        String state = e.getSQLState();
        if (state != null && (state.startsWith("40") || state.startsWith("08"))) {
            return true;
        }
        return e.getErrorCode() == 1213 || e.getErrorCode() == 1205;
    }
}
