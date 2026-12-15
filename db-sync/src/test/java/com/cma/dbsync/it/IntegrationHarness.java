package com.cma.dbsync.it;

import com.cma.dbsync.core.BatchPolicy;
import com.cma.dbsync.core.ChangeRecord;
import com.cma.dbsync.core.EventKind;
import com.cma.dbsync.core.LatencyRecorder;
import com.cma.dbsync.core.SqlPlanner;
import com.cma.dbsync.core.SyncMetrics;
import com.cma.dbsync.core.TargetTable;
import com.cma.dbsync.engine.HikariPoolFactory;
import com.cma.dbsync.engine.JdbcBatchApplier;
import com.cma.dbsync.engine.SyncException;
import com.cma.dbsync.engine.TargetMetadataRepository;
import com.cma.dbsync.spec.DatabaseType;
import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.spec.SyncSpecParser;
import com.cma.dbsync.spec.TableSpec;
import com.cma.dbsync.tools.DataGenerator;
import com.cma.dbsync.tools.WriteWorkload;
import com.cma.dbsync.verify.ChecksumVerifier;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Assertions;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Full-chain shortened integration scenario shared by MySQL 8.0 and PostgreSQL 14 tests. */
public final class IntegrationHarness {

    public static final long INITIAL_ROWS = 100_000L;
    public static final int TPS = 100;
    public static final long WRITER_DURATION_SECONDS = 14;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    public record Endpoint(String jdbcUrl, String user, String password, String database) {
    }

    private IntegrationHarness() {
    }

    public static void runScenario(DatabaseType dialect, Endpoint source, Endpoint target, Path workDir) throws Exception {
        String schema = dialect == DatabaseType.MYSQL ? target.database() : "public";
        String sourceSchema = dialect == DatabaseType.MYSQL ? source.database() : "public";
        createSchema(dialect, source, sourceSchema);
        createSchema(dialect, target, schema);
        Path csv = workDir.resolve("seed.csv");
        DataGenerator.generateCsv(csv, INITIAL_ROWS);
        DataGenerator.loadCsv(dialect, source.jdbcUrl(), source.user(), source.password(), "orders", csv);
        DataGenerator.loadCsv(dialect, target.jdbcUrl(), target.user(), target.password(), "orders", csv);

        probeInProcessApplier(dialect, source, target, schema, workDir);

        int statusPort = freePort();
        Path offsetFile = workDir.resolve("offsets.dat");
        Path schemaHistory = workDir.resolve("schema-history.dat");
        Path metricsFile = workDir.resolve("metrics.json");
        Path specFile = workDir.resolve("spec.json");
        Files.writeString(specFile, specJson(dialect, source, target, statusPort, offsetFile, schemaHistory, metricsFile));

        Process run1 = startSync(specFile, workDir.resolve("dbsync-run1.log"));
        try {
            ProcessHandle p1 = run1.toHandle();
            waitForLog(run1, workDir.resolve("dbsync-run1.log"), "Starting streaming", 60_000, p1);
            long probeId = INITIAL_ROWS + 1_000_000L;
            insertProbe(dialect, source, probeId);
            waitForStatus(statusPort, "probe processed", node -> node.path("processedEvents").asLong() >= 1,
                    60_000, p1);
            waitForCondition("probe visible on target", () -> countWhereId(dialect, target, probeId) == 1, 30_000);

            ExecutorService writerPool = Executors.newSingleThreadExecutor();
            try {
                WriteWorkload workload = new WriteWorkload(new WriteWorkload.Config(dialect, source.jdbcUrl(),
                        source.user(), source.password(), "orders", INITIAL_ROWS, TPS, WRITER_DURATION_SECONDS, 42L,
                        workDir.resolve("writer-stats.json")));
                Future<WriteWorkload.Result> writerFuture = writerPool.submit(workload::run);
                Thread.sleep(4_000);
                JsonNode beforeRestart = fetchStatus(statusPort);
                Assertions.assertTrue(beforeRestart.get("processedEvents").asLong() > 10,
                        "first db-sync process should process events before restart");
                long exited = stopProcess(run1);
                Assertions.assertTrue(exited >= 0);
                Assertions.assertTrue(Files.size(offsetFile) > 0, "offset file must persist across restart");
                if (dialect == DatabaseType.MYSQL) {
                    Assertions.assertTrue(Files.exists(schemaHistory), "MySQL schema history file must persist");
                }

                Thread.sleep(1_500);
                Process run2 = startSync(specFile, workDir.resolve("dbsync-run2.log"));
                try {
                    waitForLog(run2, workDir.resolve("dbsync-run2.log"), "Starting streaming", 60_000, run2.toHandle());
                    waitForStatus(statusPort, "resumed events", node -> node.path("processedEvents").asLong() >= 1,
                            60_000, run2.toHandle());
                    WriteWorkload.Result writerResult = writerFuture.get(60, TimeUnit.SECONDS);
                    Assertions.assertTrue(writerResult.inserts() > 0, "insert ops expected");
                    Assertions.assertTrue(writerResult.updates() > 0, "update ops expected");
                    Assertions.assertTrue(writerResult.deletes() > 0, "delete ops expected");
                    Assertions.assertTrue(writerResult.totalOps() > 500, "steady TPS workload expected");

                    ChecksumVerifier.Result verifyResult = waitForChecksum(dialect, source, target, 90_000);
                    Assertions.assertTrue(verifyResult.matched(),
                            "final checksum must match: " + verifyResult.message() + " diffs=" + verifyResult.diffs());
                    Assertions.assertEquals(verifyResult.sourceRows(), verifyResult.targetRows());
                    Assertions.assertNotEquals(INITIAL_ROWS, verifyResult.sourceRows(),
                            "mixed insert/delete should change row count");
                    Assertions.assertEquals(0, verifyResult.mismatchedBuckets());

                    JsonNode afterRestart = fetchStatus(statusPort);
                    long secondProcessed = afterRestart.get("processedEvents").asLong();
                    Assertions.assertTrue(secondProcessed > 0);
                    Assertions.assertTrue(secondProcessed < writerResult.totalOps() + 1,
                            "second process should resume from offsets rather than replay all events: "
                                    + secondProcessed + " vs " + writerResult.totalOps());
                    Assertions.assertTrue(afterRestart.has("lagSeconds"));

                    stopProcess(run2);
                    Assertions.assertTrue(Files.exists(metricsFile), "metrics file must be written on shutdown");
                    JsonNode metrics = MAPPER.readTree(Files.readString(metricsFile));
                    Assertions.assertTrue(metrics.get("count").asLong() >= writerResult.totalOps(),
                            "latency samples should cover all workload changes: " + metrics);
                    Assertions.assertTrue(metrics.get("p95Ms").asLong() < 15_000, "latency sanity: " + metrics);
                    Assertions.assertTrue(metrics.get("p95Ms").asLong() >= metrics.get("p50Ms").asLong());

                    // Tamper one target row and prove the verifier detects a non-zero difference.
                    execute(dialect, target, "UPDATE orders SET note='tampered' WHERE id=1");
                    ChecksumVerifier.Result tampered = ChecksumVerifier.verify(verifyConfig(dialect, source, target));
                    Assertions.assertFalse(tampered.matched(), "verifier must detect tampered row");
                    Assertions.assertEquals(1, tampered.mismatchedBuckets());
                } catch (Throwable t) {
                    dumpLogIfFailed(workDir.resolve("dbsync-run2.log"), t);
                    if (run2.isAlive()) {
                        run2.destroyForcibly();
                    }
                    throw t;
                }
            } finally {
                writerPool.shutdownNow();
            }
        } catch (Throwable t) {
            dumpLogIfFailed(workDir.resolve("dbsync-run1.log"), t);
            if (run1.isAlive()) {
                run1.destroyForcibly();
            }
            throw t;
        }
    }

    private static void insertProbe(DatabaseType dialect, Endpoint source, long probeId) throws Exception {
        long now = System.currentTimeMillis();
        try (Connection c = DataGenerator.connect(dialect, source.jdbcUrl(), source.user(), source.password());
             PreparedStatement ps = c.prepareStatement("INSERT INTO orders "
                     + "(id, customer_id, status, amount, note, src_ts_ms, updated_at) "
                     + "VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP(3))")) {
            ps.setLong(1, probeId);
            ps.setInt(2, 1);
            ps.setInt(3, 1);
            ps.setBigDecimal(4, new BigDecimal("1.23"));
            ps.setString(5, "probe");
            ps.setLong(6, now);
            ps.executeUpdate();
        }
    }

    private static String specJson(DatabaseType dialect, Endpoint source, Endpoint target, int statusPort,
                                   Path offsetFile, Path schemaHistory, Path metricsFile) {
        boolean mysql = dialect == DatabaseType.MYSQL;
        String type = mysql ? "mysql" : "postgresql";
        return """
                {
                  "source": {"type": "%s", "jdbcUrl": "%s", "user": "%s", "password": "%s", "database": "%s"}%s
                  "target": {"type": "%s", "jdbcUrl": "%s", "user": "%s", "password": "%s", "database": "%s"}%s
                  "tables": [
                    {"sourceTable": "orders", "targetTable": "orders", "primaryKey": ["id"], "timestampColumn": "src_ts_ms"}
                  ],
                  "offsetFile": "%s",
                  "schemaHistoryFile": "%s",
                  "metricsFile": "%s",
                  "statusHost": "127.0.0.1",
                  "statusPort": %d,
                  "batchSize": 200,
                  "commitIntervalMs": 100,
                  "targetPoolSize": 4,
                  "snapshotMode": "no_data",
                  "slotName": "cma_it_slot",
                  "publicationName": "cma_it_pub",
                  "topicPrefix": "cma_it",
                  "serverId": 184055
                }
                """.formatted(type, source.jdbcUrl(), source.user(), source.password(), source.database(),
                mysql ? "," : ", \"schema\": \"public\",",
                type, target.jdbcUrl(), target.user(), target.password(), target.database(),
                mysql ? "," : ", \"schema\": \"public\",",
                offsetFile, schemaHistory, metricsFile, statusPort);
    }

    private static void createSchema(DatabaseType dialect, Endpoint ep, String schema) throws Exception {
        String mysqlDdl = "CREATE TABLE orders ("
                + "id BIGINT NOT NULL, customer_id INT NOT NULL, status INT NOT NULL, amount DECIMAL(12,2) NOT NULL, "
                + "note VARCHAR(64) NOT NULL, src_ts_ms BIGINT NOT NULL, updated_at TIMESTAMP(3) NOT NULL, "
                + "PRIMARY KEY (id)) ENGINE=InnoDB";
        String pgDdl = "CREATE TABLE orders ("
                + "id BIGINT PRIMARY KEY, customer_id INTEGER NOT NULL, status INTEGER NOT NULL, "
                + "amount NUMERIC(12,2) NOT NULL, note VARCHAR(64) NOT NULL, src_ts_ms BIGINT NOT NULL, "
                + "updated_at TIMESTAMP(3) NOT NULL)";
        try (Connection c = DataGenerator.connect(dialect, ep.jdbcUrl(), ep.user(), ep.password());
             Statement st = c.createStatement()) {
            st.execute(dialect == DatabaseType.MYSQL ? mysqlDdl : pgDdl);
        }
    }

    private static void probeInProcessApplier(DatabaseType dialect, Endpoint source, Endpoint target, String schema,
                                              Path workDir) throws Exception {
        String ddl = dialect == DatabaseType.MYSQL
                ? "CREATE TABLE applier_probe (id BIGINT PRIMARY KEY, note VARCHAR(64) NOT NULL, updated_at TIMESTAMP(3) NULL)"
                : "CREATE TABLE applier_probe (id BIGINT PRIMARY KEY, note VARCHAR(64) NOT NULL, updated_at TIMESTAMP(3))";
        execute(dialect, target, ddl);

        boolean mysql = dialect == DatabaseType.MYSQL;
        String type = mysql ? "mysql" : "postgresql";
        String json = """
                {
                  "source": {"type": "%s", "jdbcUrl": "%s", "user": "%s", "password": "%s", "database": "%s"%s},
                  "target": {"type": "%s", "jdbcUrl": "%s", "user": "%s", "password": "%s", "database": "%s"%s},
                  "tables": [{"sourceTable": "orders", "targetTable": "applier_probe", "primaryKey": ["id"]}],
                  "offsetFile": "%s",
                  "batchSize": 2,
                  "commitIntervalMs": 50,
                  "targetPoolSize": 2
                }
                """.formatted(type, source.jdbcUrl(), source.user(), source.password(), source.database(),
                mysql ? "" : ", \"schema\": \"public\"",
                type, target.jdbcUrl(), target.user(), target.password(), target.database(),
                mysql ? "" : ", \"schema\": \"" + schema + "\"", workDir.resolve("probe-offsets.dat"));
        SyncSpec spec = SyncSpecParser.parseJson(json);
        HikariDataSource pool = HikariPoolFactory.createTargetPool(spec);
        try {
            TargetMetadataRepository repo = new TargetMetadataRepository(pool, dialect);
            SqlPlanner planner = new SqlPlanner(spec);
            LatencyRecorder latency = new LatencyRecorder();
            SyncMetrics metrics = new SyncMetrics(System.currentTimeMillis());
            TableSpec table = spec.tables().get(0);
            JdbcBatchApplier applier = new JdbcBatchApplier(pool, spec, new BatchPolicy(2, 50), planner, repo, latency, metrics);
            long epoch = 1_797_292_800_000L;
            long now = System.currentTimeMillis();
            List<ChangeRecord> first = List.of(
                    rowChange(table, EventKind.INSERT, 1L, "a", epoch, now - 10),
                    rowChange(table, EventKind.INSERT, 2L, "b", epoch, now - 5));
            applier.apply(first);
            Assertions.assertEquals(2L, queryLong(dialect, target, "SELECT COUNT(*) FROM applier_probe"));
            Assertions.assertEquals("a", queryString(dialect, target, "SELECT note FROM applier_probe WHERE id=1"));
            Timestamp ts = queryTimestamp(dialect, target, "SELECT updated_at FROM applier_probe WHERE id=1");
            Assertions.assertEquals(epoch, ts.getTime());

            ChangeRecord upd = rowChange(table, EventKind.UPDATE, 1L, "c", epoch + 1000, now);
            ChangeRecord del = new ChangeRecord(table, EventKind.DELETE, null,
                    new LinkedHashMap<>(Map.of("id", 2L)), now, "probe");
            applier.apply(List.of(upd, del));
            Assertions.assertEquals(1L, queryLong(dialect, target, "SELECT COUNT(*) FROM applier_probe"));
            Assertions.assertEquals("c", queryString(dialect, target, "SELECT note FROM applier_probe WHERE id=1"));
            Assertions.assertEquals(epoch + 1000, queryTimestamp(dialect, target,
                    "SELECT updated_at FROM applier_probe WHERE id=1").getTime());

            // Idempotent re-apply of the same update+delete must converge to the same state.
            applier.apply(List.of(upd, del));
            Assertions.assertEquals(1L, queryLong(dialect, target, "SELECT COUNT(*) FROM applier_probe"));
            Assertions.assertEquals("c", queryString(dialect, target, "SELECT note FROM applier_probe WHERE id=1"));
            Assertions.assertEquals(6, latency.snapshot().count());
            Assertions.assertEquals(6, metrics.processedEvents());
            Assertions.assertTrue(metrics.committedBatches() >= 2);
            Assertions.assertTrue(latency.snapshot().p95Ms() >= 0);

            Assertions.assertThrows(SyncException.class,
                    () -> repo.get(new TargetTable(dialect, schema, "no_such_table")));
        } finally {
            pool.close();
        }
    }

    private static ChangeRecord rowChange(TableSpec table, EventKind op, long id, String note, long epoch, long srcTs) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("note", note);
        row.put("updated_at", epoch);
        return new ChangeRecord(table, op, row, null, srcTs, "probe");
    }

    private static ChecksumVerifier.Config verifyConfig(DatabaseType dialect, Endpoint source, Endpoint target) {
        return new ChecksumVerifier.Config(dialect, source.jdbcUrl(), source.user(), source.password(), "orders",
                dialect, target.jdbcUrl(), target.user(), target.password(), "orders", List.of("id"), 64);
    }

    private static ChecksumVerifier.Result waitForChecksum(DatabaseType dialect, Endpoint source, Endpoint target,
                                                           long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        ChecksumVerifier.Result last = null;
        while (System.currentTimeMillis() < deadline) {
            last = ChecksumVerifier.verify(verifyConfig(dialect, source, target));
            if (last.matched()) {
                return last;
            }
            Thread.sleep(500);
        }
        if (last == null) {
            throw new AssertionError("checksum verification did not run");
        }
        return last;
    }

    private static Process startSync(Path specFile, Path logFile) throws IOException {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        ProcessBuilder pb = new ProcessBuilder(javaBin, "-Xmx256m", "-Duser.timezone=UTC",
                "-cp", classpath, "com.cma.dbsync.Main", "--spec", specFile.toString());
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.to(logFile.toFile()));
        return pb.start();
    }

    private static long stopProcess(Process process) throws Exception {
        process.destroy();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("db-sync process did not exit within 30s");
        }
        return process.exitValue();
    }

    private static void waitForLog(Process process, Path logFile, String needle, long timeoutMs, ProcessHandle handle)
            throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (Files.exists(logFile) && Files.readString(logFile, StandardCharsets.UTF_8).contains(needle)) {
                return;
            }
            if (!process.isAlive() && handle != null && !handle.isAlive()) {
                throw new AssertionError("db-sync exited before log contained '" + needle + "'\n" + tail(logFile));
            }
            Thread.sleep(150);
        }
        throw new AssertionError("timeout waiting for log '" + needle + "'\n" + tail(logFile));
    }

    private static void waitForStatus(int port, String what,
                                      java.util.function.Predicate<JsonNode> predicate, long timeoutMs,
                                      ProcessHandle handle) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try {
                if (predicate.test(fetchStatus(port))) {
                    return;
                }
            } catch (Exception ignored) {
                // status server not ready yet
            }
            if (handle != null && !handle.isAlive()) {
                throw new AssertionError("db-sync exited while waiting for " + what);
            }
            Thread.sleep(150);
        }
        throw new AssertionError("timeout waiting for " + what);
    }

    private static void waitForCondition(String what, CheckedBoolean condition, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.get()) {
                return;
            }
            Thread.sleep(150);
        }
        throw new AssertionError("timeout waiting for " + what);
    }

    @FunctionalInterface
    private interface CheckedBoolean {
        boolean get() throws Exception;
    }

    private static JsonNode fetchStatus(int port) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/status"))
                .timeout(Duration.ofSeconds(2)).GET().build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) {
            throw new IOException("status endpoint returned " + resp.statusCode());
        }
        return MAPPER.readTree(resp.body());
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        }
    }

    private static void execute(DatabaseType dialect, Endpoint ep, String sql) throws Exception {
        try (Connection c = DataGenerator.connect(dialect, ep.jdbcUrl(), ep.user(), ep.password());
             Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private static long queryLong(DatabaseType dialect, Endpoint ep, String sql) throws Exception {
        try (Connection c = DataGenerator.connect(dialect, ep.jdbcUrl(), ep.user(), ep.password());
             Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String queryString(DatabaseType dialect, Endpoint ep, String sql) throws Exception {
        try (Connection c = DataGenerator.connect(dialect, ep.jdbcUrl(), ep.user(), ep.password());
             Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static Timestamp queryTimestamp(DatabaseType dialect, Endpoint ep, String sql) throws Exception {
        try (Connection c = DataGenerator.connect(dialect, ep.jdbcUrl(), ep.user(), ep.password());
             Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getTimestamp(1);
        }
    }

    private static long countWhereId(DatabaseType dialect, Endpoint ep, long id) {
        try {
            return queryLong(dialect, ep, "SELECT COUNT(*) FROM orders WHERE id=" + id);
        } catch (Exception e) {
            return -1;
        }
    }

    private static String tail(Path log) {
        try {
            if (!Files.exists(log)) {
                return "(no log file)";
            }
            List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
            int from = Math.max(0, lines.size() - 80);
            return String.join("\n", lines.subList(from, lines.size()));
        } catch (IOException e) {
            return "(cannot read log: " + e.getMessage() + ")";
        }
    }

    private static void dumpLogIfFailed(Path log, Throwable t) {
        if (t instanceof AssertionError) {
            System.err.println("--- db-sync log tail (" + log.getFileName() + ") ---\n" + tail(log));
        }
    }
}
