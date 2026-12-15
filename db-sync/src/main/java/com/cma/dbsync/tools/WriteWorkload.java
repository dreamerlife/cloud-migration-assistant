package com.cma.dbsync.tools;

import com.cma.dbsync.core.SqlBuilder;
import com.cma.dbsync.spec.DatabaseType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.BitSet;
import java.util.Random;
import java.util.TimeZone;

/**
 * Continuous mixed insert/update/delete writer with stable TPS and per-operation src_ts_ms.
 * Used by the 1-hour long run and the shortened integration test.
 */
public final class WriteWorkload {

    private static final Logger LOGGER = LoggerFactory.getLogger(WriteWorkload.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Config(
            DatabaseType dialect,
            String jdbcUrl,
            String user,
            String password,
            String table,
            long initialRows,
            int tps,
            long durationSeconds,
            long seed,
            Path statsFile) {
    }

    public record Result(
            String dialect,
            String table,
            long initialRows,
            int targetTps,
            long requestedDurationSeconds,
            long startedAtMs,
            long endedAtMs,
            long actualDurationMs,
            long totalOps,
            long inserts,
            long updates,
            long deletes,
            long liveRowsAfter,
            long maxId,
            long behindCount,
            boolean interrupted,
            long[] perSecond) {

        public ObjectNode toJson() {
            ObjectNode root = MAPPER.createObjectNode();
            root.put("dialect", dialect);
            root.put("table", table);
            root.put("initialRows", initialRows);
            root.put("targetTps", targetTps);
            root.put("requestedDurationSeconds", requestedDurationSeconds);
            root.put("startedAtMs", startedAtMs);
            root.put("endedAtMs", endedAtMs);
            root.put("actualDurationMs", actualDurationMs);
            root.put("totalOps", totalOps);
            ObjectNode ops = root.putObject("ops");
            ops.put("insert", inserts);
            ops.put("update", updates);
            ops.put("delete", deletes);
            root.put("actualOpsPerSecond", actualDurationMs > 0 ? totalOps * 1000.0 / actualDurationMs : 0.0);
            root.put("liveRowsAfter", liveRowsAfter);
            root.put("maxId", maxId);
            root.put("behindCount", behindCount);
            root.put("interrupted", interrupted);
            ArrayNode ps = root.putArray("perSecond");
            for (long v : perSecond) {
                ps.add(v);
            }
            return root;
        }
    }

    private final Config config;
    private volatile boolean stopRequested;

    public WriteWorkload(Config config) {
        if (config.tps() < 1) {
            throw new IllegalArgumentException("tps must be >= 1");
        }
        if (config.durationSeconds() < 1) {
            throw new IllegalArgumentException("durationSeconds must be >= 1");
        }
        if (!config.table().matches("[A-Za-z_][A-Za-z0-9_$]*")) {
            throw new IllegalArgumentException("invalid table name: " + config.table());
        }
        this.config = config;
    }

    public void requestStop() {
        stopRequested = true;
    }

    public Result run() throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        DatabaseType dialect = config.dialect();
        String qTable = SqlBuilder.quoteIdentifier(dialect, config.table());
        String insertSql = "INSERT INTO " + qTable
                + " (id, customer_id, status, amount, note, src_ts_ms, updated_at) VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP(3))";
        String updateSql = "UPDATE " + qTable
                + " SET customer_id=?, status=?, amount=?, note=?, src_ts_ms=?, updated_at=CURRENT_TIMESTAMP(3) WHERE id=?";
        String deleteSql = "DELETE FROM " + qTable + " WHERE id=?";

        BitSet live = new BitSet();
        if (config.initialRows() > 0) {
            int max = (int) Math.min(config.initialRows(), Integer.MAX_VALUE - 16L);
            live.set(1, max + 1);
        }
        long nextId = config.initialRows() + 1;
        Random random = new Random(config.seed());
        long inserts = 0;
        long updates = 0;
        long deletes = 0;
        long total = 0;
        long behind = 0;
        boolean interrupted = false;
        long[] perSecond = new long[(int) Math.min(config.durationSeconds() + 2, Integer.MAX_VALUE)];
        long startedAtMs = System.currentTimeMillis();
        long startNanos = System.nanoTime();
        long intervalNanos = 1_000_000_000L / config.tps();
        long durationNanos = config.durationSeconds() * 1_000_000_000L;

        try (Connection connection = DataGenerator.connect(dialect, config.jdbcUrl(), config.user(), config.password());
             PreparedStatement insertPs = connection.prepareStatement(insertSql);
             PreparedStatement updatePs = connection.prepareStatement(updateSql);
             PreparedStatement deletePs = connection.prepareStatement(deleteSql)) {
            connection.setAutoCommit(false);
            long opIndex = 0;
            while (opIndex < Long.MAX_VALUE) {
                long targetNanos = startNanos + opIndex * intervalNanos;
                long nowNanos = System.nanoTime();
                if (nowNanos - startNanos >= durationNanos || stopRequested) {
                    break;
                }
                if (targetNanos > nowNanos) {
                    long sleepNanos = targetNanos - nowNanos;
                    long sleepMs = sleepNanos / 1_000_000L;
                    int sleepNs = (int) (sleepNanos % 1_000_000L);
                    try {
                        Thread.sleep(sleepMs, sleepNs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        interrupted = true;
                        break;
                    }
                } else if (opIndex > 0) {
                    behind++;
                }
                long srcTs = System.currentTimeMillis();
                int choice = random.nextInt(100);
                if (choice < 20) {
                    inserts += doInsert(connection, insertPs, live, nextId++, random, srcTs);
                } else if (choice < 70) {
                    updates += doUpdate(connection, updatePs, live, nextId, random, srcTs);
                } else {
                    deletes += doDelete(connection, deletePs, live, nextId, random);
                }
                total++;
                long elapsed = System.nanoTime() - startNanos;
                int sec = (int) Math.min(perSecond.length - 1, Math.max(0, elapsed / 1_000_000_000L));
                perSecond[sec]++;
                opIndex++;
                if (opIndex % 1200 == 0) {
                    LOGGER.info("writer progress: {} ops, last 1200 in {}s ({} insert / {} update / {} delete)",
                            total, 12, inserts, updates, deletes);
                }
            }
            if (connection.isClosed() == false) {
                connection.commit();
            }
        }
        long endedAtMs = System.currentTimeMillis();
        long liveRows = live.cardinality();
        Result result = new Result(dialect.name().toLowerCase(), config.table(), config.initialRows(), config.tps(),
                config.durationSeconds(), startedAtMs, endedAtMs, endedAtMs - startedAtMs, total, inserts, updates,
                deletes, liveRows, nextId - 1, behind, interrupted, perSecond);
        if (config.statsFile() != null) {
            if (config.statsFile().toAbsolutePath().getParent() != null) {
                Files.createDirectories(config.statsFile().toAbsolutePath().getParent());
            }
            Files.writeString(config.statsFile(), MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(result.toJson()) + "\n",
                    StandardCharsets.UTF_8);
        }
        return result;
    }

    private long doInsert(Connection c, PreparedStatement ps, BitSet live, long id, Random random, long srcTs)
            throws SQLException {
        live.set((int) id);
        ps.setLong(1, id);
        ps.setInt(2, random.nextInt(10_000));
        ps.setInt(3, random.nextInt(7));
        ps.setBigDecimal(4, BigDecimal.valueOf((id % 100_000L) * 100 + (id % 100), 2));
        ps.setString(5, "ins-" + id);
        ps.setLong(6, srcTs);
        if (ps.executeUpdate() != 1) {
            c.rollback();
            throw new SQLException("insert did not affect 1 row for id " + id);
        }
        c.commit();
        return 1;
    }

    private long doUpdate(Connection c, PreparedStatement ps, BitSet live, long nextId, Random random, long srcTs)
            throws SQLException {
        int id = pickLive(live, nextId, random);
        if (id < 0) {
            return 0;
        }
        ps.setInt(1, random.nextInt(10_000));
        ps.setInt(2, random.nextInt(7));
        ps.setBigDecimal(3, BigDecimal.valueOf(random.nextInt(100_000) * 100L + random.nextInt(100), 2));
        ps.setString(4, "upd-" + id + "-" + srcTs);
        ps.setLong(5, srcTs);
        ps.setInt(6, id);
        int affected = ps.executeUpdate();
        c.commit();
        if (affected == 0) {
            live.clear(id);
        }
        return 1;
    }

    private long doDelete(Connection c, PreparedStatement ps, BitSet live, long nextId, Random random)
            throws SQLException {
        for (int attempt = 0; attempt < 3; attempt++) {
            int id = pickLive(live, nextId, random);
            if (id < 0) {
                return 0;
            }
            ps.setInt(1, id);
            int affected = ps.executeUpdate();
            c.commit();
            live.clear(id);
            if (affected > 0) {
                return 1;
            }
        }
        return 1;
    }

    private static int pickLive(BitSet live, long nextId, Random random) {
        int maxId = (int) Math.min(nextId - 1, Integer.MAX_VALUE - 1L);
        if (maxId < 1 || live.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < 100; i++) {
            int candidate = 1 + random.nextInt(maxId);
            if (live.get(candidate)) {
                return candidate;
            }
        }
        int next = live.nextSetBit(1);
        if (next < 0) {
            return -1;
        }
        if (next > maxId) {
            return -1;
        }
        return next;
    }
}
