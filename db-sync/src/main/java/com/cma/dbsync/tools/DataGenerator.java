package com.cma.dbsync.tools;

import com.cma.dbsync.core.SqlBuilder;
import com.cma.dbsync.spec.DatabaseType;
import org.postgresql.core.BaseConnection;
import org.postgresql.copy.CopyManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.TimeZone;

/** Data generator/loader CLI for T0-08 verification (10M rows long run and shortened integration test). */
public final class DataGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(DataGenerator.class);
    private static final String COLUMNS = "(id, customer_id, status, amount, note, src_ts_ms, updated_at)";

    private DataGenerator() {
    }

    public static void main(String[] args) throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        if (args.length == 0) {
            System.err.println("usage: DataGenerator generate|load|write [--option value ...]");
            System.exit(2);
            return;
        }
        String mode = args[0];
        Map<String, String> opts = parseOptions(args, 1);
        switch (mode) {
            case "generate" -> {
                long rows = longOpt(opts, "rows", -1);
                Path csv = Path.of(required(opts, "csv"));
                boolean force = Boolean.parseBoolean(opts.getOrDefault("force", "false"));
                if (Files.exists(csv) && Files.size(csv) > 0 && !force) {
                    LOGGER.info("CSV already exists ({} bytes), skipping generation: {}", Files.size(csv), csv);
                } else {
                    long start = System.currentTimeMillis();
                    generateCsv(csv, rows);
                    LOGGER.info("generated {} rows to {} in {} ms", rows, csv, System.currentTimeMillis() - start);
                }
            }
            case "load" -> {
                DatabaseType type = DatabaseType.parse(required(opts, "type"));
                String url = required(opts, "jdbc-url");
                String user = required(opts, "user");
                String password = opts.getOrDefault("password", "");
                String table = required(opts, "table");
                Path csv = Path.of(required(opts, "csv"));
                long start = System.currentTimeMillis();
                long loaded = loadCsv(type, url, user, password, table, csv);
                LOGGER.info("loaded {} rows into {} ({}) from {} in {} ms", loaded, table, type, csv,
                        System.currentTimeMillis() - start);
            }
            case "write" -> {
                DatabaseType type = DatabaseType.parse(required(opts, "type"));
                WriteWorkload.Config cfg = new WriteWorkload.Config(
                        type,
                        required(opts, "jdbc-url"),
                        required(opts, "user"),
                        opts.getOrDefault("password", ""),
                        required(opts, "table"),
                        longOpt(opts, "initial-rows", 0),
                        intOpt(opts, "tps", 100),
                        longOpt(opts, "duration-seconds", 3600),
                        longOpt(opts, "seed", 42),
                        opts.containsKey("stats-file") ? Path.of(opts.get("stats-file")) : null);
                WriteWorkload workload = new WriteWorkload(cfg);
                WriteWorkload.Result r = workload.run();
                LOGGER.info("writer finished: {} ops ({} insert / {} update / {} delete) in {} ms, liveRows={}, behind={}",
                        r.totalOps(), r.inserts(), r.updates(), r.deletes(), r.actualDurationMs(), r.liveRowsAfter(),
                        r.behindCount());
            }
            default -> {
                System.err.println("unknown mode: " + mode);
                System.exit(2);
            }
        }
    }

    public static Connection connect(DatabaseType dialect, String jdbcUrl, String user, String password)
            throws SQLException {
        String url = jdbcUrl;
        if (dialect == DatabaseType.MYSQL) {
            url = appendParam(url, "connectionTimeZone", "UTC");
            url = appendParam(url, "forceConnectionTimeZoneToSession", "true");
            url = appendParam(url, "allowPublicKeyRetrieval", "true");
            url = appendParam(url, "allowLoadLocalInfile", "true");
        }
        Connection connection = DriverManager.getConnection(url, user, password == null ? "" : password);
        try (Statement st = connection.createStatement()) {
            st.execute(dialect == DatabaseType.MYSQL ? "SET time_zone = '+00:00'" : "SET TIME ZONE 'UTC'");
        }
        return connection;
    }

    public static String appendParam(String url, String key, String value) {
        if (url.contains(key + "=")) {
            return url;
        }
        char sep = url.contains("?") ? '&' : '?';
        return url + sep + key + "=" + value;
    }

    public static void generateCsv(Path csv, long rows) throws IOException {
        if (rows < 1) {
            throw new IllegalArgumentException("--rows must be >= 1");
        }
        if (csv.toAbsolutePath().getParent() != null) {
            Files.createDirectories(csv.toAbsolutePath().getParent());
        }
        Path tmp = csv.resolveSibling(csv.getFileName() + ".tmp");
        try (BufferedWriter writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
            StringBuilder sb = new StringBuilder(160);
            for (long id = 1; id <= rows; id++) {
                sb.setLength(0);
                sb.append(id).append(',')
                        .append(id % 10_000).append(',')
                        .append(id % 7).append(',')
                        .append(id % 100_000).append('.').append(String.format("%02d", id % 100)).append(',')
                        .append("seed-").append(id).append(',')
                        .append(1_765_756_800_000L + id).append(',')
                        .append("2026-12-15 00:00:00.000\n");
                writer.write(sb.toString());
                if (id % 1_000_000L == 0) {
                    LOGGER.info("generated {} rows", id);
                }
            }
        }
        Files.move(tmp, csv, StandardCopyOption.REPLACE_EXISTING);
    }

    public static long loadCsv(DatabaseType dialect, String jdbcUrl, String user, String password, String table,
                               Path csv) throws Exception {
        if (!table.matches("[A-Za-z_][A-Za-z0-9_$]*")) {
            throw new IllegalArgumentException("invalid table name: " + table);
        }
        String quotedTable = SqlBuilder.quoteIdentifier(dialect, table);
        try (Connection connection = connect(dialect, jdbcUrl, user, password)) {
            if (dialect == DatabaseType.MYSQL) {
                String path = csv.toAbsolutePath().toString().replace("\\", "\\\\").replace("'", "\\'");
                String sql = "LOAD DATA LOCAL INFILE '" + path + "' INTO TABLE " + quotedTable
                        + " CHARACTER SET utf8mb4 FIELDS TERMINATED BY ',' LINES TERMINATED BY '\\n' "
                        + "(id, customer_id, status, amount, note, src_ts_ms, updated_at)";
                try (Statement st = connection.createStatement()) {
                    st.execute(sql);
                }
                try (Statement st = connection.createStatement();
                     var rs = st.executeQuery("SELECT COUNT(*) FROM " + quotedTable)) {
                    rs.next();
                    return rs.getLong(1);
                }
            }
            connection.setAutoCommit(false);
            BaseConnection pg = connection.unwrap(BaseConnection.class);
            CopyManager copy = new CopyManager(pg);
            try (BufferedReader reader = Files.newBufferedReader(csv, StandardCharsets.UTF_8)) {
                copy.copyIn("COPY " + quotedTable + " " + COLUMNS + " FROM STDIN WITH (FORMAT csv)", reader);
            }
            connection.commit();
            try (Statement st = connection.createStatement();
                 var rs = st.executeQuery("SELECT COUNT(*) FROM " + quotedTable)) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static Map<String, String> parseOptions(String[] args, int from) {
        Map<String, String> map = new HashMap<>();
        for (int i = from; i < args.length; i++) {
            String a = args[i];
            if (!a.startsWith("--")) {
                throw new IllegalArgumentException("unexpected argument: " + a);
            }
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException(a + " requires a value");
            }
            map.put(a.substring(2), args[++i]);
        }
        return map;
    }

    private static String required(Map<String, String> opts, String key) {
        String v = opts.get(key);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("missing required option --" + key);
        }
        return v;
    }

    private static long longOpt(Map<String, String> opts, String key, long def) {
        String v = opts.get(key);
        return v == null ? def : Long.parseLong(v);
    }

    private static int intOpt(Map<String, String> opts, String key, int def) {
        String v = opts.get(key);
        return v == null ? def : Integer.parseInt(v);
    }
}
