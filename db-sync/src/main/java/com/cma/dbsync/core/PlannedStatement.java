package com.cma.dbsync.core;

import java.util.List;
import java.util.Map;

/** One SQL statement to execute for a change, with ordered parameter columns and value source. */
public record PlannedStatement(String sql, List<String> parameterColumns, Map<String, Object> values) {

    public PlannedStatement {
        parameterColumns = List.copyOf(parameterColumns);
        values = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(values));
    }
}
