package com.cma.dbsync;

import com.cma.dbsync.core.BatchPolicy;
import com.cma.dbsync.core.DebeziumEventParser;
import com.cma.dbsync.core.LatencyRecorder;
import com.cma.dbsync.core.SqlPlanner;
import com.cma.dbsync.core.SyncMetrics;
import com.cma.dbsync.core.TableRouter;
import com.cma.dbsync.core.TargetTable;
import com.cma.dbsync.engine.DebeziumPropertiesBuilder;
import com.cma.dbsync.engine.HikariPoolFactory;
import com.cma.dbsync.engine.JdbcBatchApplier;
import com.cma.dbsync.engine.SyncChangeConsumer;
import com.cma.dbsync.engine.TargetMetadataRepository;
import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.spec.SyncSpecParser;
import com.cma.dbsync.status.StatusServer;
import com.zaxxer.hikari.HikariDataSource;
import io.debezium.engine.ChangeEvent;
import io.debezium.engine.DebeziumEngine;
import io.debezium.engine.format.Json;
import io.debezium.engine.spi.OffsetCommitPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 数据库增量同步（PRD DB-03）。由迁移执行节点以子进程启动：
 *   db-sync --spec /path/task.json --status-port 18080
 * 读取 Debezium 变更事件，按主键幂等写入目标库，按事务顺序应用；
 * 通过 status-port 暴露增量延迟（秒）供节点上报。
 */
public final class Main {

    private static final Logger LOGGER = LoggerFactory.getLogger(Main.class);

    private Main() {
    }

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        if (args.length == 1 && ("--help".equals(args[0]) || "-h".equals(args[0]))) {
            printUsage();
            return;
        }
        SyncSpec spec;
        try {
            spec = SyncSpecParser.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println("db-sync configuration error: " + e.getMessage());
            System.exit(2);
            return;
        }
        try {
            run(spec);
        } catch (Throwable t) {
            LOGGER.error("db-sync failed", t);
            System.err.println("db-sync failed: " + t.getMessage());
            System.exit(1);
        }
    }

    private static void printUsage() {
        System.out.println("""
                Usage: db-sync [--spec task.json] [options]
                Parses a JSON task spec and/or CLI options:
                  --source-type mysql|postgresql   --source-jdbc URL   --source-user U --source-password P
                  --source-database DB             --target-type ...    --target-jdbc URL --target-user U --target-password P
                  --target-database DB             --tables src:target:pk1+pk2[:tsCol],...
                  --offset-file PATH               --schema-history-file PATH
                  --status-host HOST               --status-port PORT
                  --batch-size N                   --commit-interval-ms MS
                  --target-pool-size N             --snapshot-mode MODE
                  --server-id N                    --slot-name NAME --publication-name NAME --topic-prefix PREFIX
                  --ddl-policy ignore|fail         --metrics-file PATH  --offset-flush-interval-ms MS
                """);
    }

    static void run(SyncSpec spec) throws Exception {
        createParentDirs(spec);
        HikariDataSource pool = HikariPoolFactory.createTargetPool(spec);
        LatencyRecorder latency = new LatencyRecorder();
        if (spec.metricsFile() != null) {
            Path metricsPath = Path.of(spec.metricsFile());
            if (Files.exists(metricsPath)) {
                latency.load(metricsPath);
            }
        }
        SyncMetrics metrics = new SyncMetrics(System.currentTimeMillis());
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "db-sync-engine");
            t.setDaemon(false);
            return t;
        });
        StatusServer statusServer = new StatusServer(spec.statusHost(), spec.statusPort(), metrics, latency,
                System::currentTimeMillis);
        AtomicBoolean engineClosed = new AtomicBoolean();
        AtomicBoolean cleaned = new AtomicBoolean();
        AtomicReference<DebeziumEngine<ChangeEvent<String, String>>> engineRef = new AtomicReference<>();
        Object cleanupLock = new Object();
        Runnable cleanup = () -> {
            synchronized (cleanupLock) {
                if (cleaned.compareAndSet(false, true)) {
                    DebeziumEngine<ChangeEvent<String, String>> eng = engineRef.get();
                    if (eng != null && engineClosed.compareAndSet(false, true)) {
                        try {
                            eng.close();
                        } catch (Exception e) {
                            LOGGER.warn("error while closing engine: {}", e.getMessage());
                        }
                    }
                    if (spec.metricsFile() != null) {
                        try {
                            latency.save(Path.of(spec.metricsFile()));
                        } catch (RuntimeException e) {
                            LOGGER.warn("failed to save metrics file: {}", e.getMessage());
                        }
                    }
                    statusServer.close();
                    pool.close();
                    executor.shutdownNow();
                }
            }
        };
        Thread shutdownHook = new Thread(cleanup, "db-sync-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        try {
            TargetMetadataRepository metadataRepository = new TargetMetadataRepository(pool, spec.targetType());
            SqlPlanner sqlPlanner = new SqlPlanner(spec);
            for (var table : spec.tables()) {
                metadataRepository.get(TargetTable.resolve(table, spec));
            }
            TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(),
                    spec.topicPrefix());
            DebeziumEventParser parser = new DebeziumEventParser(router, spec);
            BatchPolicy batchPolicy = new BatchPolicy(spec.batchSize(), spec.commitIntervalMs());
            JdbcBatchApplier applier = new JdbcBatchApplier(pool, spec, batchPolicy, sqlPlanner,
                    metadataRepository, latency, metrics);
            SyncChangeConsumer consumer = new SyncChangeConsumer(parser, applier, metrics, spec.ddlPolicy());
            statusServer.start();
            metrics.setState("STARTING");
            Properties props = DebeziumPropertiesBuilder.build(spec);
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            DebeziumEngine<ChangeEvent<String, String>> engine = DebeziumEngine.create(Json.class)
                    .using(props)
                    .using(OffsetCommitPolicy.always())
                    .notifying(consumer)
                    .using(new DebeziumEngine.ConnectorCallback() {
                        @Override
                        public void taskStarted() {
                            metrics.markConnectorStarted();
                            metrics.setState("RUNNING");
                        }

                        @Override
                        public void pollingStarted() {
                            metrics.markStreamingStarted();
                        }
                    })
                    .using((success, message, error) -> {
                        if (error != null) {
                            failure.set(error);
                            metrics.setLastError(String.valueOf(error.getMessage()));
                            metrics.setState("FAILED");
                            LOGGER.error("Debezium engine completed with error: {}", message, error);
                        } else {
                            metrics.setState("STOPPED");
                            LOGGER.info("Debezium engine stopped: {}", message);
                        }
                        done.countDown();
                    })
                    .build();
            engineRef.set(engine);
            LOGGER.info("db-sync starting: source={} target={} tables={} offsetFile={} status=http://{}:{}/status",
                    spec.sourceJdbcUrl(), spec.targetJdbcUrl(), spec.tables().size(), spec.offsetFile(),
                    spec.statusHost(), statusServer.port());
            executor.submit(engine);
            done.await();
            cleanup.run();
            if (failure.get() != null) {
                throw new IllegalStateException("Debezium engine failed", failure.get());
            }
        } finally {
            cleanup.run();
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
                // JVM is already shutting down
            }
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private static void createParentDirs(SyncSpec spec) {
        try {
            createParent(Path.of(spec.offsetFile()));
            createParent(Path.of(spec.schemaHistoryFile()));
            if (spec.metricsFile() != null) {
                createParent(Path.of(spec.metricsFile()));
            }
        } catch (Exception e) {
            throw new IllegalStateException("failed to create state directories: " + e.getMessage(), e);
        }
    }

    private static void createParent(Path path) throws java.io.IOException {
        Path abs = path.toAbsolutePath();
        if (abs.getParent() != null) {
            Files.createDirectories(abs.getParent());
        }
    }
}
