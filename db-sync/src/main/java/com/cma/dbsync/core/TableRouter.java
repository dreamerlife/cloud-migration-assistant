package com.cma.dbsync.core;

import com.cma.dbsync.spec.DatabaseType;
import com.cma.dbsync.spec.TableSpec;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Maps Debezium topic destinations to configured table specifications. */
public final class TableRouter {

    private final String topicPrefix;
    private final Map<String, TableSpec> byQualifiedName = new HashMap<>();
    private final Map<String, TableSpec> byUnqualifiedName = new HashMap<>();
    private final Map<String, List<String>> ambiguousUnqualified = new HashMap<>();

    public TableRouter(List<TableSpec> tables, DatabaseType sourceType, String defaultSourceQualifier, String topicPrefix) {
        this.topicPrefix = topicPrefix == null ? "" : topicPrefix.trim().toLowerCase(Locale.ROOT);
        for (TableSpec t : tables) {
            String qualifier = t.sourceQualifier(sourceType, defaultSourceQualifier);
            String qualified = norm(qualifier + "." + t.sourceTableName());
            byQualifiedName.put(qualified, t);
            String simple = norm(t.sourceTableName());
            if (byUnqualifiedName.containsKey(simple) && byUnqualifiedName.get(simple) != t) {
                ambiguousUnqualified.computeIfAbsent(simple, k -> new java.util.ArrayList<>())
                        .add(qualified);
            } else {
                byUnqualifiedName.put(simple, t);
            }
        }
    }

    public TableSpec route(String destination) {
        if (destination == null || destination.isBlank()) {
            return null;
        }
        String normDest = norm(destination);
        TableSpec exact = byQualifiedName.get(normDest);
        if (exact != null) {
            return exact;
        }
        if (!topicPrefix.isEmpty() && normDest.startsWith(topicPrefix + ".")) {
            String stripped = normDest.substring(topicPrefix.length() + 1);
            TableSpec byStripped = byQualifiedName.get(stripped);
            if (byStripped != null) {
                return byStripped;
            }
            // topicPrefix + "." + schema + "." + table
            int idx = stripped.indexOf('.');
            if (idx > 0) {
                TableSpec t = byQualifiedName.get(stripped);
                if (t != null) {
                    return t;
                }
            }
        }
        int lastDot = normDest.lastIndexOf('.');
        if (lastDot >= 0) {
            String lastTwo = normDest.substring(normDest.lastIndexOf('.', lastDot - 1) + 1);
            TableSpec byLastTwo = byQualifiedName.get(lastTwo);
            if (byLastTwo != null) {
                return byLastTwo;
            }
        }
        String simple = lastDot >= 0 ? normDest.substring(lastDot + 1) : normDest;
        if (ambiguousUnqualified.containsKey(simple)) {
            throw new IllegalArgumentException("ambiguous table destination '" + destination + "', specify schema/db");
        }
        return byUnqualifiedName.get(simple);
    }

    public TableSpec routeOrThrow(String destination) {
        TableSpec spec = route(destination);
        if (spec == null) {
            throw new IllegalArgumentException("no configured table matches destination: " + destination);
        }
        return spec;
    }

    public TableSpec routeFromSourceFields(String qualifier, String table) {
        if (table == null || table.isBlank()) {
            return null;
        }
        if (qualifier != null && !qualifier.isBlank()) {
            return byQualifiedName.get(norm(qualifier + "." + table));
        }
        return byUnqualifiedName.get(norm(table));
    }

    private static String norm(String s) {
        return s.trim().toLowerCase(Locale.ROOT);
    }
}
