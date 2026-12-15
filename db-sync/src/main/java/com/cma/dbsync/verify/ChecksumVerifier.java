package com.cma.dbsync.verify;

import com.cma.dbsync.core.SqlBuilder;
import com.cma.dbsync.spec.DatabaseType;
import com.cma.dbsync.tools.DataGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Verifies source/target tables with row count + primary-key segmented hashing.
 * Streams rows from both sides and compares per-bucket counts and 96-bit XOR hashes.
 */
public final class ChecksumVerifier {

    private static final Logger LOGGER = LoggerFactory.getLogger(ChecksumVerifier.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record Config(
            DatabaseType sourceType,
            String sourceJdbcUrl,
            String sourceUser,
            String sourcePassword,
            String sourceTable,
            DatabaseType targetType,
            String targetJdbcUrl,
            String targetUser,
            String targetPassword,
            String targetTable,
            List<String> primaryKey,
            int buckets) {
    }

    public record Result(boolean matched, long sourceRows, long targetRows, int buckets, int mismatchedBuckets,
                         List<ChecksumSupport.BucketDiff> diffs, List<String> columns, String message) {
        public ObjectNode toJson() {
            ObjectNode root = MAPPER.createObjectNode();
            root.put("matched", matched);
            root.put("sourceRows", sourceRows);
            root.put("targetRows", targetRows);
            root.put("rowCountDiff", targetRows - sourceRows);
            root.put("buckets", buckets);
            root.put("mismatchedBuckets", mismatchedBuckets);
            root.put("diff", mismatchedBuckets + (sourceRows == targetRows ? 0 : 1));
            root.put("message", message);
            ArrayNode cols = root.putArray("columns");
            for (String c : columns) {
                cols.add(c);
            }
            ArrayNode diffArr = root.putArray("mismatches");
            for (ChecksumSupport.BucketDiff d : diffs) {
                ObjectNode n = diffArr.addObject();
                n.put("bucket", d.bucket());
                n.put("sourceCount", d.sourceCount());
                n.put("targetCount", d.targetCount());
                n.put("sourceHash", d.sourceHash());
                n.put("targetHash", d.targetHash());
            }
            return root;
        }
    }

    private ChecksumVerifier() {
    }

    public static Result verify(Config cfg) throws Exception {
        if (cfg.buckets() < 1) {
            throw new IllegalArgumentException("buckets must be >= 1");
        }
        if (cfg.sourceType() != cfg.targetType()) {
            throw new IllegalArgumentException("verifier supports homogeneous database types only");
        }
        List<String> sourceColumns;
        List<String> targetColumns;
        try (Connection sc = DataGenerator.connect(cfg.sourceType(), cfg.sourceJdbcUrl(), cfg.sourceUser(), cfg.sourcePassword());
             Connection tc = DataGenerator.connect(cfg.targetType(), cfg.targetJdbcUrl(), cfg.targetUser(), cfg.targetPassword())) {
            sourceColumns = loadColumns(sc, cfg.sourceType(), cfg.sourceTable());
            targetColumns = loadColumns(tc, cfg.targetType(), cfg.targetTable());
            List<String> normalizedTarget = targetColumns.stream().map(c -> c.toLowerCase(Locale.ROOT)).toList();
            List<String> normalizedSource = sourceColumns.stream().map(c -> c.toLowerCase(Locale.ROOT)).toList();
            if (!normalizedSource.equals(normalizedTarget)) {
                return new Result(false, 0, 0, cfg.buckets(), cfg.buckets(), List.of(), sourceColumns,
                        "column list/order differs: source=" + sourceColumns + " target=" + targetColumns);
            }
            int[] pkIndexes = resolvePkIndexes(sourceColumns, cfg.primaryKey());
            ChecksumSupport.Accumulator sourceAcc = stream(sc, cfg.sourceType(), cfg.sourceTable(), sourceColumns, pkIndexes, cfg.buckets());
            ChecksumSupport.Accumulator targetAcc = stream(tc, cfg.targetType(), cfg.targetTable(), targetColumns, pkIndexes, cfg.buckets());
            ChecksumSupport.CompareResult cmp = ChecksumSupport.compare(sourceAcc, targetAcc, cfg.buckets());
            String message = cmp.matched()
                    ? "row counts and all " + cfg.buckets() + " pk-segmented hash buckets match"
                    : "mismatch: sourceRows=" + cmp.sourceRows() + " targetRows=" + cmp.targetRows()
                            + " mismatchedBuckets=" + cmp.mismatchedBuckets();
            return new Result(cmp.matched(), cmp.sourceRows(), cmp.targetRows(), cfg.buckets(),
                    cmp.mismatchedBuckets(), cmp.diffs(), sourceColumns, message);
        }
    }

    private static List<String> loadColumns(Connection connection, DatabaseType dialect, String table) throws SQLException {
        String qualifier = null;
        String tableName = table;
        int dot = table.lastIndexOf('.');
        if (dot > 0) {
            qualifier = table.substring(0, dot);
            tableName = table.substring(dot + 1);
        }
        DatabaseMetaData md = connection.getMetaData();
        List<String[]> rows = new ArrayList<>();
        if (dialect == DatabaseType.MYSQL) {
            String catalog = qualifier != null ? qualifier : connection.getCatalog();
            collectColumns(md.getColumns(catalog, null, tableName, "%"), tableName, rows);
        } else {
            String schema = qualifier != null ? qualifier : "public";
            collectColumns(md.getColumns(null, schema, tableName, "%"), tableName, rows);
            if (rows.isEmpty()) {
                collectColumns(md.getColumns(connection.getCatalog(), schema, tableName, "%"), tableName, rows);
            }
        }
        if (rows.isEmpty()) {
            throw new SQLException("table not found or has no columns: " + table);
        }
        rows.sort(Comparator.comparingInt(r -> Integer.parseInt(r[0])));
        return rows.stream().map(r -> r[1]).toList();
    }

    private static void collectColumns(ResultSet rs, String tableName, List<String[]> rows) throws SQLException {
        try (rs) {
            while (rs.next()) {
                String name = rs.getString("TABLE_NAME");
                if (name != null && !name.equalsIgnoreCase(tableName)) {
                    continue;
                }
                String ordinal = "0";
                try {
                    ordinal = rs.getString("ORDINAL_POSITION");
                } catch (SQLException ignored) {
                    // fallback ordering
                }
                if (ordinal == null || ordinal.isBlank()) {
                    ordinal = "0";
                }
                rows.add(new String[] {ordinal, rs.getString("COLUMN_NAME")});
            }
        }
    }

    private static int[] resolvePkIndexes(List<String> columns, List<String> pk) {
        Map<String, Integer> idx = new HashMap<>();
        for (int i = 0; i < columns.size(); i++) {
            idx.put(columns.get(i).toLowerCase(Locale.ROOT), i);
        }
        int[] indexes = new int[pk.size()];
        for (int i = 0; i < pk.size(); i++) {
            Integer position = idx.get(pk.get(i).toLowerCase(Locale.ROOT));
            if (position == null) {
                throw new IllegalArgumentException("primary key column '" + pk.get(i) + "' not found in table columns " + columns);
            }
            indexes[i] = position;
        }
        return indexes;
    }

    private static ChecksumSupport.Accumulator stream(Connection connection, DatabaseType dialect, String table,
                                                       List<String> columns, int[] pkIndexes, int buckets)
            throws SQLException {
        String select = "SELECT " + columns.stream()
                .map(c -> SqlBuilder.quoteIdentifier(dialect, c))
                .reduce((a, b) -> a + ", " + b).orElseThrow();
        String qualified = qualifyTable(dialect, table);
        ChecksumSupport.Accumulator acc = new ChecksumSupport.Accumulator(buckets);
        String sql = "SELECT " + select.substring("SELECT ".length()) + " FROM " + qualified;
        LOGGER.info("verifying {} with {} buckets: {}", qualified, buckets, sql);
        Statement stmt = null;
        ResultSet rs = null;
        try {
            if (dialect == DatabaseType.MYSQL) {
                stmt = connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
                stmt.setFetchSize(Integer.MIN_VALUE);
            } else {
                connection.setAutoCommit(false);
                stmt = connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
                stmt.setFetchSize(10_000);
            }
            rs = stmt.executeQuery(sql);
            Object[] values = new Object[columns.size()];
            long processed = 0;
            while (rs.next()) {
                for (int i = 0; i < columns.size(); i++) {
                    values[i] = rs.getObject(i + 1);
                }
                acc.addRow(values, pkIndexes);
                processed++;
                if (processed % 1_000_000L == 0) {
                    LOGGER.info("verified {} rows from {}", processed, qualified);
                }
            }
            if (dialect == DatabaseType.POSTGRESQL) {
                connection.commit();
            }
        } finally {
            if (rs != null) {
                try {
                    rs.close();
                } catch (SQLException ignored) {
                }
            }
            if (stmt != null) {
                try {
                    stmt.close();
                } catch (SQLException ignored) {
                }
            }
        }
        return acc;
    }

    private static String qualifyTable(DatabaseType dialect, String table) {
        int dot = table.lastIndexOf('.');
        if (dot > 0) {
            return SqlBuilder.quoteIdentifier(dialect, table.substring(0, dot)) + "."
                    + SqlBuilder.quoteIdentifier(dialect, table.substring(dot + 1));
        }
        return SqlBuilder.quoteIdentifier(dialect, table);
    }

    public static void main(String[] args) throws Exception {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        Map<String, String> opts = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (!args[i].startsWith("--") || i + 1 >= args.length) {
                throw new IllegalArgumentException("invalid option: " + args[i]);
            }
            opts.put(args[i].substring(2), args[++i]);
        }
        DatabaseType sourceType = DatabaseType.parse(required(opts, "source-type"));
        DatabaseType targetType = DatabaseType.parse(required(opts, "target-type"));
        String sourceTable = required(opts, "source-table");
        String targetTable = opts.getOrDefault("target-table", sourceTable);
        List<String> pk = List.of(required(opts, "primary-key").split("\\+"));
        int buckets = Integer.parseInt(opts.getOrDefault("buckets", "64"));
        Config cfg = new Config(sourceType, required(opts, "source-jdbc"), required(opts, "source-user"),
                opts.getOrDefault("source-password", ""), sourceTable,
                targetType, required(opts, "target-jdbc"), required(opts, "target-user"),
                opts.getOrDefault("target-password", ""), targetTable, pk, buckets);
        Result result = verify(cfg);
        String json = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(result.toJson()) + "\n";
        if (opts.containsKey("output")) {
            Path out = Path.of(opts.get("output"));
            if (out.toAbsolutePath().getParent() != null) {
                Files.createDirectories(out.toAbsolutePath().getParent());
            }
            Files.writeString(out, json, StandardCharsets.UTF_8);
        }
        System.out.println(json);
        if (!result.matched()) {
            System.exit(1);
        }
    }

    private static String required(Map<String, String> opts, String key) {
        String v = opts.get(key);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("missing required option --" + key);
        }
        return v;
    }
}
