package com.cma.dbsync.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Ordered target table column metadata with case-insensitive lookup. */
public final class TableMetadata {

    private final List<ColumnMetadata> columns;
    private final Map<String, ColumnMetadata> byName = new LinkedHashMap<>();

    public TableMetadata(List<ColumnMetadata> columns) {
        this.columns = List.copyOf(columns);
        for (ColumnMetadata c : this.columns) {
            byName.put(c.name().toLowerCase(Locale.ROOT), c);
        }
    }

    public List<ColumnMetadata> columns() {
        return columns;
    }

    public ColumnMetadata column(String name) {
        if (name == null) {
            return null;
        }
        ColumnMetadata exact = columns.stream().filter(c -> c.name().equals(name)).findFirst().orElse(null);
        if (exact != null) {
            return exact;
        }
        return byName.get(name.toLowerCase(Locale.ROOT));
    }

    public Map<String, ColumnMetadata> byLowerCaseName() {
        return Collections.unmodifiableMap(byName);
    }
}
