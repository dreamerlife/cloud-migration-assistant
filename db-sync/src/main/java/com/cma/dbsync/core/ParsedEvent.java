package com.cma.dbsync.core;

import com.cma.dbsync.spec.TableSpec;

/** Result of classifying and converting one Debezium record. */
public record ParsedEvent(
        String destination,
        EventKind kind,
        TableSpec table,
        ChangeRecord change,
        String ddlStatement) {

    public boolean isDml() {
        return change != null && kind.isDml();
    }
}
