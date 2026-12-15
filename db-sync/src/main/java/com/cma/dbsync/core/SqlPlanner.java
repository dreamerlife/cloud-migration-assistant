package com.cma.dbsync.core;

import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.spec.TableSpec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Converts a change record into an idempotent SQL statement for the target dialect. */
public final class SqlPlanner {

    private final SyncSpec spec;
    private final Map<TableSpec, TargetTable> targets = new ConcurrentHashMap<>();

    public SqlPlanner(SyncSpec spec) {
        this.spec = spec;
    }

    public TargetTable targetTable(TableSpec table) {
        return targets.computeIfAbsent(table, t -> TargetTable.resolve(t, spec));
    }

    public PlannedStatement plan(ChangeRecord change) {
        TableSpec table = change.table();
        TargetTable target = targetTable(table);
        if (change.operation() == EventKind.DELETE) {
            Map<String, Object> key = change.key();
            LinkedHashMap<String, Object> pkValues = KeyMapper.extract(table.primaryKey(), key);
            LinkedHashMap<String, Object> values = new LinkedHashMap<>();
            for (String pk : table.primaryKey()) {
                values.put(pk, pkValues.get(pk));
            }
            String sql = SqlBuilder.deleteSql(spec.targetType(), target, table.primaryKey());
            return new PlannedStatement(sql, table.primaryKey(), values);
        }
        Map<String, Object> row = change.row();
        if (row == null || row.isEmpty()) {
            throw new IllegalArgumentException("upsert change has empty row for table " + table.sourceTable());
        }
        // Validate that all primary key columns are present and non-null.
        KeyMapper.extract(table.primaryKey(), row);
        List<String> columns = new ArrayList<>(row.keySet());
        String sql = SqlBuilder.upsertSql(spec.targetType(), target, columns, table.primaryKey());
        return new PlannedStatement(sql, columns, row);
    }
}
