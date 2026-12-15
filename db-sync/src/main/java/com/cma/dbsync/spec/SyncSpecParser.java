package com.cma.dbsync.spec;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Parses {@code --spec <file.json>} and command line overrides into {@link SyncSpec}.
 * CLI options override values from the JSON file.
 */
public final class SyncSpecParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> SNAPSHOT_MODES =
            Set.of("initial", "no_data", "initial_only", "when_needed", "always", "configuration_based", "custom");

    private SyncSpecParser() {
    }

    public static SyncSpec parse(String[] args) {
        return parse(args, path -> {
            try {
                return Files.readString(Path.of(path), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalArgumentException("cannot read spec file " + path + ": " + e.getMessage(), e);
            }
        });
    }

    public static SyncSpec parse(String[] args, Function<String, String> fileLoader) {
        ObjectNode root = MAPPER.createObjectNode();
        String specPath = null;
        for (int i = 0; i < args.length; i++) {
            if ("--spec".equals(args[i])) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("--spec requires a file path");
                }
                specPath = args[i + 1];
                break;
            }
        }
        if (specPath != null) {
            String json = fileLoader.apply(specPath);
            try {
                JsonNode node = MAPPER.readTree(json);
                if (node == null || !node.isObject()) {
                    throw new IllegalArgumentException("spec file must contain a JSON object");
                }
                root = (ObjectNode) node;
            } catch (IOException e) {
                throw new IllegalArgumentException("invalid spec JSON: " + e.getMessage(), e);
            }
        }
        applyCli(root, args);
        return fromJsonNode(root);
    }

    public static SyncSpec parseJson(String json) {
        try {
            JsonNode node = MAPPER.readTree(json);
            if (node == null || !node.isObject()) {
                throw new IllegalArgumentException("spec must be a JSON object");
            }
            return fromJsonNode((ObjectNode) node);
        } catch (IOException e) {
            throw new IllegalArgumentException("invalid spec JSON: " + e.getMessage(), e);
        }
    }

    private static void applyCli(ObjectNode root, String[] args) {
        for (int i = 0; i < args.length; i++) {
            String flag = args[i];
            if ("--spec".equals(flag)) {
                i++;
                continue;
            }
            if (!flag.startsWith("--")) {
                throw new IllegalArgumentException("unexpected argument: " + flag);
            }
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException(flag + " requires a value");
            }
            String value = args[i + 1];
            i++;
            switch (flag) {
                case "--source-type" -> putText(section(root, "source"), "type", value);
                case "--source-jdbc", "--source-jdbc-url" -> putText(section(root, "source"), "jdbcUrl", value);
                case "--source-user" -> putText(section(root, "source"), "user", value);
                case "--source-password" -> putText(section(root, "source"), "password", value);
                case "--source-database" -> putText(section(root, "source"), "database", value);
                case "--source-schema" -> putText(section(root, "source"), "schema", value);
                case "--target-type" -> putText(section(root, "target"), "type", value);
                case "--target-jdbc", "--target-jdbc-url" -> putText(section(root, "target"), "jdbcUrl", value);
                case "--target-user" -> putText(section(root, "target"), "user", value);
                case "--target-password" -> putText(section(root, "target"), "password", value);
                case "--target-database" -> putText(section(root, "target"), "database", value);
                case "--target-schema" -> putText(section(root, "target"), "schema", value);
                case "--tables" -> {
                    ArrayNode arr = MAPPER.createArrayNode();
                    for (String item : value.split(",")) {
                        if (!item.isBlank()) {
                            TableSpec t = TableSpec.parseCompact(item.trim());
                            ObjectNode tn = arr.addObject();
                            tn.put("sourceTable", t.sourceTable());
                            if (t.targetTable() != null) {
                                tn.put("targetTable", t.targetTable());
                            }
                            ArrayNode pk = tn.putArray("primaryKey");
                            t.primaryKey().forEach(pk::add);
                            if (t.timestampColumn() != null) {
                                tn.put("timestampColumn", t.timestampColumn());
                            }
                        }
                    }
                    if (arr.isEmpty()) {
                        throw new IllegalArgumentException("--tables requires at least one table");
                    }
                    root.set("tables", arr);
                }
                case "--offset-file" -> root.put("offsetFile", value);
                case "--schema-history-file" -> root.put("schemaHistoryFile", value);
                case "--status-host" -> root.put("statusHost", value);
                case "--status-port" -> root.put("statusPort", parseInteger(flag, value));
                case "--batch-size" -> root.put("batchSize", parseInteger(flag, value));
                case "--commit-interval-ms" -> root.put("commitIntervalMs", parseLong(flag, value));
                case "--target-pool-size", "--pool-size" -> root.put("targetPoolSize", parseInteger(flag, value));
                case "--snapshot-mode" -> root.put("snapshotMode", value);
                case "--slot-name" -> root.put("slotName", value);
                case "--publication-name" -> root.put("publicationName", value);
                case "--topic-prefix" -> root.put("topicPrefix", value);
                case "--server-id" -> root.put("serverId", parseLong(flag, value));
                case "--ddl-policy" -> root.put("ddlPolicy", value);
                case "--metrics-file" -> root.put("metricsFile", value);
                case "--offset-flush-interval-ms" -> root.put("offsetFlushIntervalMs", parseLong(flag, value));
                default -> throw new IllegalArgumentException("unknown option: " + flag);
            }
        }
    }

    private static ObjectNode section(ObjectNode root, String name) {
        JsonNode existing = root.get(name);
        if (existing instanceof ObjectNode obj) {
            return obj;
        }
        return root.putObject(name);
    }

    private static void putText(ObjectNode obj, String field, String value) {
        obj.put(field, value);
    }

    private static int parseInteger(String flag, String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " requires an integer: " + value);
        }
    }

    private static long parseLong(String flag, String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " requires a number: " + value);
        }
    }

    private static SyncSpec fromJsonNode(ObjectNode root) {
        JsonNode source = root.path("source");
        JsonNode target = root.path("target");
        if (!source.isObject()) {
            throw new IllegalArgumentException("source configuration is required");
        }
        if (!target.isObject()) {
            throw new IllegalArgumentException("target configuration is required");
        }
        DatabaseType sourceType = DatabaseType.parse(text(source, "type"));
        DatabaseType targetType = DatabaseType.parse(text(target, "type"));
        if (sourceType != targetType) {
            throw new IllegalArgumentException(
                    "only homogeneous sync is supported (source " + sourceType + ", target " + targetType + ")");
        }
        String sourceJdbcUrl = requiredText(source, "jdbcUrl", "source.jdbcUrl");
        String targetJdbcUrl = requiredText(target, "jdbcUrl", "target.jdbcUrl");
        JdbcUrl parsedSource = JdbcUrl.parse(sourceJdbcUrl, sourceType);
        JdbcUrl parsedTarget = JdbcUrl.parse(targetJdbcUrl, targetType);

        String sourceDatabase = optionalText(source, "database", parsedSource.database());
        String targetDatabase = optionalText(target, "database", parsedTarget.database());
        String sourceSchema = optionalText(source, "schema",
                sourceType == DatabaseType.MYSQL ? sourceDatabase : "public");
        String targetSchema = optionalText(target, "schema",
                targetType == DatabaseType.MYSQL ? targetDatabase : "public");
        String sourceUser = requiredText(source, "user", "source.user");
        String targetUser = requiredText(target, "user", "target.user");
        String sourcePassword = optionalText(source, "password", "");
        String targetPassword = optionalText(target, "password", "");

        JsonNode tablesNode = root.path("tables");
        if (!tablesNode.isArray() || tablesNode.isEmpty()) {
            throw new IllegalArgumentException("tables list is required and must not be empty");
        }
        List<TableSpec> tables = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode tn : tablesNode) {
            TableSpec spec = parseTableNode(tn);
            String key = (spec.sourceQualifier(sourceType, sourceDatabase) + "." + spec.sourceTableName())
                    .toLowerCase(Locale.ROOT);
            if (!seen.add(key)) {
                throw new IllegalArgumentException("duplicate table in tables list: " + key);
            }
            tables.add(spec);
        }

        String offsetFile = requiredRoot(root, "offsetFile");
        String schemaHistoryFile = optionalRoot(root, "schemaHistoryFile", offsetFile + ".history");
        String statusHost = optionalRoot(root, "statusHost", "127.0.0.1");
        int statusPort = intRoot(root, "statusPort", 18080);
        if (statusPort < 0 || statusPort > 65535) {
            throw new IllegalArgumentException("statusPort must be between 0 and 65535");
        }
        int batchSize = intRoot(root, "batchSize", 500);
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be >= 1");
        }
        long commitIntervalMs = longRoot(root, "commitIntervalMs", 200L);
        if (commitIntervalMs < 1) {
            throw new IllegalArgumentException("commitIntervalMs must be >= 1");
        }
        int targetPoolSize = intRoot(root, "targetPoolSize", 8);
        if (targetPoolSize < 1) {
            throw new IllegalArgumentException("targetPoolSize must be >= 1");
        }
        String snapshotMode = optionalRoot(root, "snapshotMode", "no_data").toLowerCase(Locale.ROOT);
        if (!SNAPSHOT_MODES.contains(snapshotMode) && !("recovery".equals(snapshotMode) && sourceType == DatabaseType.MYSQL)) {
            throw new IllegalArgumentException("unsupported snapshotMode: " + snapshotMode);
        }
        String slotName = optionalRoot(root, "slotName", "cma_dbsync");
        String publicationName = optionalRoot(root, "publicationName", slotName + "_pub");
        String topicPrefix = optionalRoot(root, "topicPrefix", "cma");
        long serverId = longRoot(root, "serverId", 184054L);
        if (serverId < 1 || serverId > 4294967295L) {
            throw new IllegalArgumentException("serverId must be a positive 32-bit value");
        }
        DdlPolicy ddlPolicy = DdlPolicy.parse(optionalRoot(root, "ddlPolicy", "ignore"));
        String metricsFile = root.hasNonNull("metricsFile") && !root.get("metricsFile").asText().isBlank()
                ? root.get("metricsFile").asText().trim()
                : null;
        long offsetFlushIntervalMs = longRoot(root, "offsetFlushIntervalMs", 1000L);
        if (offsetFlushIntervalMs < 1) {
            throw new IllegalArgumentException("offsetFlushIntervalMs must be >= 1");
        }
        for (TableSpec t : tables) {
            validateQualifiedName(t.sourceTable(), "sourceTable");
            if (t.targetTable() != null) {
                validateQualifiedName(t.targetTable(), "targetTable");
            }
            for (String pk : t.primaryKey()) {
                validateIdentifier(pk, "primaryKey column");
            }
            if (t.timestampColumn() != null) {
                validateIdentifier(t.timestampColumn(), "timestampColumn");
            }
        }
        return new SyncSpec(sourceType, sourceJdbcUrl, sourceUser, sourcePassword, sourceDatabase, sourceSchema,
                targetType, targetJdbcUrl, targetUser, targetPassword, targetDatabase, targetSchema,
                tables, offsetFile, schemaHistoryFile, statusHost, statusPort,
                batchSize, commitIntervalMs, targetPoolSize, snapshotMode, slotName, publicationName,
                topicPrefix, serverId, ddlPolicy, metricsFile, offsetFlushIntervalMs);
    }

    private static TableSpec parseTableNode(JsonNode tn) {
        if (tn.isTextual()) {
            return TableSpec.parseCompact(tn.asText());
        }
        if (!tn.isObject()) {
            throw new IllegalArgumentException("each table entry must be an object or string");
        }
        String source = firstText(tn, "sourceTable", "source");
        if (source == null) {
            throw new IllegalArgumentException("table entry requires sourceTable");
        }
        String target = firstText(tn, "targetTable", "target");
        JsonNode pkNode = tn.has("primaryKey") ? tn.get("primaryKey") : tn.get("pk");
        List<String> pk = new ArrayList<>();
        if (pkNode == null || pkNode.isNull()) {
            throw new IllegalArgumentException("table " + source + " requires primaryKey");
        } else if (pkNode.isArray()) {
            pkNode.forEach(n -> pk.add(n.asText()));
        } else if (pkNode.isTextual()) {
            for (String part : pkNode.asText().split("[+,]")) {
                pk.add(part);
            }
        } else {
            throw new IllegalArgumentException("invalid primaryKey for table " + source);
        }
        String timestampColumn = firstText(tn, "timestampColumn", "tsColumn");
        return new TableSpec(source, target, pk, timestampColumn);
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String f : fields) {
            JsonNode v = node.get(f);
            if (v != null && !v.isNull() && !v.asText().isBlank()) {
                return v.asText().trim();
            }
        }
        return null;
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static String requiredText(JsonNode node, String field, String label) {
        String v = text(node, field);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return v.trim();
    }

    private static String optionalText(JsonNode node, String field, String defaultValue) {
        String v = text(node, field);
        return v == null || v.isBlank() ? defaultValue : v.trim();
    }

    private static String requiredRoot(ObjectNode root, String field) {
        JsonNode v = root.get(field);
        if (v == null || v.isNull() || v.asText().isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return v.asText().trim();
    }

    private static String optionalRoot(ObjectNode root, String field, String defaultValue) {
        JsonNode v = root.get(field);
        return v == null || v.isNull() || v.asText().isBlank() ? defaultValue : v.asText().trim();
    }

    private static int intRoot(ObjectNode root, String field, int defaultValue) {
        JsonNode v = root.get(field);
        if (v == null || v.isNull()) {
            return defaultValue;
        }
        if (!v.isNumber() && !v.isTextual()) {
            throw new IllegalArgumentException(field + " must be a number");
        }
        try {
            return v.isNumber() ? v.asInt() : Integer.parseInt(v.asText().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(field + " must be an integer");
        }
    }

    private static long longRoot(ObjectNode root, String field, long defaultValue) {
        JsonNode v = root.get(field);
        if (v == null || v.isNull()) {
            return defaultValue;
        }
        try {
            return v.isNumber() ? v.asLong() : Long.parseLong(v.asText().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(field + " must be a number");
        }
    }

    private static void validateQualifiedName(String value, String label) {
        for (String part : value.split("\\.", -1)) {
            validateIdentifier(part, label);
        }
    }

    public static void validateIdentifier(String value, String label) {
        if (value == null || !value.matches("[A-Za-z_][A-Za-z0-9_$]*")) {
            throw new IllegalArgumentException("invalid " + label + " identifier: " + value);
        }
    }
}
