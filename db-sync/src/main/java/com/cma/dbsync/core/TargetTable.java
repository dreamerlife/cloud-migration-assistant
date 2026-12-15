package com.cma.dbsync.core;

import com.cma.dbsync.spec.DatabaseType;
import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.spec.TableSpec;

/** Resolved target table (dialect + qualifier + table name). */
public record TargetTable(DatabaseType dialect, String qualifier, String table) {

    public static TargetTable resolve(TableSpec spec, SyncSpec config) {
        String qualifier = spec.targetQualifier(config.targetType(), config.targetDefaultQualifier());
        String table = spec.targetTableName();
        return new TargetTable(config.targetType(), qualifier, table);
    }
}
