package com.cma.dbsync.spec;

import java.util.Arrays;
import java.util.List;

/**
 * Table mapping: source table -> target table, primary key columns and optional source timestamp column.
 * Table names may be qualified ({@code db.table} / {@code schema.table}); an unqualified target inherits
 * the target endpoint's database/schema.
 */
public record TableSpec(String sourceTable, String targetTable, List<String> primaryKey, String timestampColumn) {

    public TableSpec {
        if (sourceTable == null || sourceTable.isBlank()) {
            throw new IllegalArgumentException("table sourceTable is required");
        }
        sourceTable = sourceTable.trim();
        targetTable = targetTable == null || targetTable.isBlank() ? null : targetTable.trim();
        if (primaryKey == null || primaryKey.isEmpty()) {
            throw new IllegalArgumentException("table " + sourceTable + " requires at least one primary key column");
        }
        primaryKey = List.copyOf(primaryKey.stream().map(String::trim).filter(s -> !s.isEmpty()).toList());
        if (primaryKey.isEmpty()) {
            throw new IllegalArgumentException("table " + sourceTable + " requires at least one primary key column");
        }
        timestampColumn = timestampColumn == null || timestampColumn.isBlank() ? null : timestampColumn.trim();
    }

    public static TableSpec of(String sourceTable, String targetTable, List<String> primaryKey, String timestampColumn) {
        return new TableSpec(sourceTable, targetTable, primaryKey, timestampColumn);
    }

    /** Parse CLI form {@code source[:target][:pk1+pk2][:timestampColumn]}. */
    public static TableSpec parseCompact(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("empty table specification");
        }
        String[] parts = text.split(":", -1);
        if (parts.length < 2 || parts.length > 4) {
            throw new IllegalArgumentException(
                    "invalid table spec '" + text + "', expected source:target:pk1+pk2[:timestampColumn]");
        }
        String source = parts[0].trim();
        String target = parts[1].trim();
        List<String> pk = parts.length >= 3 && !parts[2].isBlank()
                ? Arrays.stream(parts[2].split("\\+")).map(String::trim).filter(s -> !s.isEmpty()).toList()
                : List.of();
        if (pk.isEmpty()) {
            throw new IllegalArgumentException("invalid table spec '" + text + "', primary key is required");
        }
        String ts = parts.length == 4 ? parts[3].trim() : null;
        return new TableSpec(source, target, pk, ts);
    }

    public String sourceQualifier(DatabaseType type, String defaultQualifier) {
        int dot = sourceTable.lastIndexOf('.');
        if (dot > 0) {
            return sourceTable.substring(0, dot);
        }
        return defaultQualifier == null ? type.defaultSchema() : defaultQualifier;
    }

    public String sourceTableName() {
        int dot = sourceTable.lastIndexOf('.');
        return dot >= 0 ? sourceTable.substring(dot + 1) : sourceTable;
    }

    public String targetTableName() {
        if (targetTable == null) {
            return sourceTableName();
        }
        int dot = targetTable.lastIndexOf('.');
        return dot >= 0 ? targetTable.substring(dot + 1) : targetTable;
    }

    public String targetQualifier(DatabaseType type, String defaultQualifier) {
        if (targetTable != null) {
            int dot = targetTable.lastIndexOf('.');
            if (dot > 0) {
                return targetTable.substring(0, dot);
            }
        }
        return defaultQualifier == null ? type.defaultSchema() : defaultQualifier;
    }

    /** Returns {@code qualifier.table} when a qualifier is configured, otherwise just {@code table}. */
    public String qualifiedSource(DatabaseType type, String defaultQualifier) {
        String q = sourceQualifier(type, defaultQualifier);
        return q == null || q.isBlank() ? sourceTableName() : q + "." + sourceTableName();
    }

    public String qualifiedTarget(DatabaseType type, String defaultQualifier) {
        String q = targetQualifier(type, defaultQualifier);
        return q == null || q.isBlank() ? targetTableName() : q + "." + targetTableName();
    }

    public boolean isPrimaryKey(String column) {
        return primaryKey.stream().anyMatch(pk -> pk.equalsIgnoreCase(column));
    }

}
