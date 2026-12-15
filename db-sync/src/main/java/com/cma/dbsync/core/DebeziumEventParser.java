package com.cma.dbsync.core;

import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.spec.TableSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.Map;

/** Classifies Debezium JSON records and converts DML events to {@link ChangeRecord}. */
public final class DebeziumEventParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final TableRouter router;
    private final SyncSpec spec;

    public DebeziumEventParser(TableRouter router, SyncSpec spec) {
        this.router = router;
        this.spec = spec;
    }

    /** Backwards/testing convenience factory. */
    public static DebeziumEventParser of(TableRouter router, SyncSpec spec) {
        return new DebeziumEventParser(router, spec);
    }

    public ParsedEvent parse(String keyJson, String valueJson, String destination, long nowMs) {
        if (valueJson == null || valueJson.isBlank() || "null".equals(valueJson.trim())) {
            return new ParsedEvent(destination, EventKind.TOMBSTONE, null, null, null);
        }
        JsonNode valueNode = readJson(valueJson);
        if (valueNode == null) {
            return new ParsedEvent(destination, EventKind.UNKNOWN, null, null, null);
        }
        if (valueNode.isTextual()) {
            JsonNode nested = readJson(valueNode.asText());
            if (nested != null && (nested.isObject() || nested.isArray())) {
                valueNode = nested;
            }
        }
        if (!valueNode.isObject()) {
            return new ParsedEvent(destination, EventKind.UNKNOWN, null, null, null);
        }
        ObjectNode value = (ObjectNode) valueNode;
        String op = value.hasNonNull("op") ? value.get("op").asText() : null;
        EventKind kind = EventKind.fromOp(op);
        if (kind == EventKind.TRUNCATE) {
            String truncateDdl = value.hasNonNull("ddl") ? value.get("ddl").asText() : "TRUNCATE";
            return new ParsedEvent(destination, EventKind.TRUNCATE, null, null, truncateDdl);
        }
        String ddl = value.hasNonNull("ddl") ? value.get("ddl").asText() : null;
        if (ddl != null || value.has("tableChanges")) {
            return new ParsedEvent(destination, EventKind.DDL, null, null, ddl);
        }
        if (!kind.isDml()) {
            return new ParsedEvent(destination, EventKind.UNKNOWN, null, null, null);
        }
        JsonNode source = value.path("source");
        TableSpec table = resolveTable(destination, source);
        long envelopeTs = firstLong(source.get("ts_ms"), value.get("ts_ms"), null);
        if (envelopeTs <= 0) {
            envelopeTs = nowMs;
        }
        if (kind == EventKind.DELETE) {
            Map<String, Object> keySource = extractDeleteSource(keyJson, value);
            LinkedHashMap<String, Object> key = KeyMapper.extract(table.primaryKey(), keySource);
            long sourceTs = envelopeTs;
            ChangeRecord change = new ChangeRecord(table, kind, null, key, sourceTs, destination);
            return new ParsedEvent(destination, kind, table, change, null);
        }
        JsonNode after = value.get("after");
        if (after == null || !after.isObject()) {
            throw new IllegalArgumentException("DML event '" + op + "' without after image for table " + table.sourceTable());
        }
        Map<String, Object> row = JsonValues.objectToMap(after);
        KeyMapper.extract(table.primaryKey(), row);
        long sourceTs = envelopeTs;
        if (table.timestampColumn() != null && kind != EventKind.READ) {
            String actual = KeyMapper.findKey(row, table.timestampColumn());
            if (actual != null) {
                Long rowTs = asLong(row.get(actual));
                if (rowTs != null && rowTs > 0) {
                    sourceTs = rowTs;
                }
            }
        }
        ChangeRecord change = new ChangeRecord(table, kind, row, null, sourceTs, destination);
        return new ParsedEvent(destination, kind, table, change, null);
    }

    private TableSpec resolveTable(String destination, JsonNode source) {
        TableSpec table = destination == null ? null : router.route(destination);
        if (table == null && source != null) {
            String db = text(source.get("db"));
            String schema = text(source.get("schema"));
            String tbl = text(source.get("table"));
            table = router.routeFromSourceFields(schema, tbl);
            if (table == null) {
                table = router.routeFromSourceFields(db, tbl);
            }
        }
        if (table == null) {
            throw new IllegalArgumentException("no configured table matches destination '" + destination + "'");
        }
        return table;
    }

    private static Map<String, Object> extractDeleteSource(String keyJson, ObjectNode value) {
        Map<String, Object> keyMap = Map.of();
        if (keyJson != null && !keyJson.isBlank() && !"null".equals(keyJson.trim())) {
            JsonNode keyNode = readJson(keyJson);
            if (keyNode != null && keyNode.isTextual()) {
                JsonNode nested = readJson(keyNode.asText());
                if (nested != null) {
                    keyNode = nested;
                }
            }
            if (keyNode != null && keyNode.isObject()) {
                keyMap = JsonValues.objectToMap(keyNode);
            }
        }
        JsonNode before = value.get("before");
        Map<String, Object> beforeMap = before != null && before.isObject() ? JsonValues.objectToMap(before) : Map.of();
        if (!beforeMap.isEmpty()) {
            return beforeMap;
        }
        return keyMap;
    }

    private static JsonNode readJson(String json) {
        try {
            JsonNode node = MAPPER.readTree(json);
            return node == null || node.isNull() ? null : node;
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asText();
    }

    private static Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(value.toString().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static long firstLong(JsonNode primary, JsonNode secondary, Long fallback) {
        Long a = primary == null || primary.isNull() ? null : asLong(primary.isNumber() ? primary.numberValue() : primary.asText());
        if (a != null && a > 0) {
            return a;
        }
        Long b = secondary == null || secondary.isNull() ? null : asLong(secondary.isNumber() ? secondary.numberValue() : secondary.asText());
        if (b != null && b > 0) {
            return b;
        }
        return fallback == null ? 0L : fallback;
    }
}
