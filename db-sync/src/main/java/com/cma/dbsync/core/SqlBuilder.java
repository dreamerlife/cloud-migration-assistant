package com.cma.dbsync.core;

import com.cma.dbsync.spec.DatabaseType;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Generates idempotent upsert/delete SQL for MySQL and PostgreSQL. */
public final class SqlBuilder {

    private SqlBuilder() {
    }

    public static String quoteIdentifier(DatabaseType dialect, String identifier) {
        if (identifier == null || !identifier.matches("[A-Za-z_][A-Za-z0-9_$]*")) {
            throw new IllegalArgumentException("invalid SQL identifier: " + identifier);
        }
        return dialect == DatabaseType.MYSQL ? "`" + identifier + "`" : "\"" + identifier + "\"";
    }

    public static String qualifiedTable(TargetTable target) {
        String table = quoteIdentifier(target.dialect(), target.table());
        if (target.qualifier() == null || target.qualifier().isBlank()) {
            return table;
        }
        return quoteIdentifier(target.dialect(), target.qualifier()) + "." + table;
    }

    public static String upsertSql(DatabaseType dialect, TargetTable target, List<String> columns, List<String> pkColumns) {
        if (columns == null || columns.isEmpty()) {
            throw new IllegalArgumentException("upsert requires at least one column");
        }
        if (pkColumns == null || pkColumns.isEmpty()) {
            throw new IllegalArgumentException("upsert requires at least one primary key column");
        }
        List<String> uniqueColumns = new ArrayList<>(new LinkedHashSet<>(columns));
        Set<String> pkLower = pkColumns.stream().map(String::toLowerCase).collect(Collectors.toSet());
        for (String pk : pkColumns) {
            boolean present = uniqueColumns.stream().anyMatch(c -> c.equalsIgnoreCase(pk));
            if (!present) {
                throw new IllegalArgumentException("primary key column '" + pk + "' is missing from upsert columns");
            }
        }
        List<String> nonPk = uniqueColumns.stream()
                .filter(c -> !pkLower.contains(c.toLowerCase()))
                .toList();
        String table = qualifiedTable(target);
        String colList = uniqueColumns.stream()
                .map(c -> quoteIdentifier(dialect, c))
                .collect(Collectors.joining(", "));
        String placeholders = uniqueColumns.stream().map(c -> "?").collect(Collectors.joining(", "));
        String quotedPks = pkColumns.stream()
                .map(p -> quoteIdentifier(dialect, p))
                .collect(Collectors.joining(", "));
        if (dialect == DatabaseType.MYSQL) {
            String updates;
            if (nonPk.isEmpty()) {
                String pk = quoteIdentifier(dialect, uniqueColumns.get(0));
                updates = pk + "=VALUES(" + pk + ")";
            } else {
                updates = nonPk.stream()
                        .map(c -> {
                            String q = quoteIdentifier(dialect, c);
                            return q + "=VALUES(" + q + ")";
                        })
                        .collect(Collectors.joining(", "));
            }
            return "INSERT INTO " + table + " (" + colList + ") VALUES (" + placeholders
                    + ") ON DUPLICATE KEY UPDATE " + updates;
        }
        String conflict = "ON CONFLICT (" + quotedPks + ")";
        if (nonPk.isEmpty()) {
            return "INSERT INTO " + table + " (" + colList + ") VALUES (" + placeholders + ") " + conflict + " DO NOTHING";
        }
        String updates = nonPk.stream()
                .map(c -> {
                    String q = quoteIdentifier(dialect, c);
                    return q + "=EXCLUDED." + q;
                })
                .collect(Collectors.joining(", "));
        return "INSERT INTO " + table + " (" + colList + ") VALUES (" + placeholders + ") "
                + conflict + " DO UPDATE SET " + updates;
    }

    public static String deleteSql(DatabaseType dialect, TargetTable target, List<String> pkColumns) {
        if (pkColumns == null || pkColumns.isEmpty()) {
            throw new IllegalArgumentException("delete requires at least one primary key column");
        }
        String where = pkColumns.stream()
                .map(p -> quoteIdentifier(dialect, p) + "=?")
                .collect(Collectors.joining(" AND "));
        return "DELETE FROM " + qualifiedTable(target) + " WHERE " + where;
    }
}
