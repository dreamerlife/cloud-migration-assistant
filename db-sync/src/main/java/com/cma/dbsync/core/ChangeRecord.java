package com.cma.dbsync.core;

import com.cma.dbsync.spec.TableSpec;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Normalized DML change applied to the target database. */
public record ChangeRecord(
        TableSpec table,
        EventKind operation,
        Map<String, Object> row,
        Map<String, Object> key,
        long sourceTsMs,
        String destination) {

    public ChangeRecord {
        row = row == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(row));
        key = key == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(key));
    }

    public boolean isDelete() {
        return operation == EventKind.DELETE;
    }
}
