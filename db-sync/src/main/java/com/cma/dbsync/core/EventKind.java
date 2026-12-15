package com.cma.dbsync.core;

import java.util.Locale;

/** Change event kinds produced by Debezium (DML plus DDL/tombstone classification). */
public enum EventKind {
    INSERT,
    UPDATE,
    DELETE,
    READ,
    DDL,
    TRUNCATE,
    TOMBSTONE,
    UNKNOWN;

    public boolean isDml() {
        return this == INSERT || this == UPDATE || this == DELETE || this == READ;
    }

    public boolean isDdl() {
        return this == DDL || this == TRUNCATE;
    }

    public static EventKind fromOp(String op) {
        if (op == null) {
            return UNKNOWN;
        }
        return switch (op.trim().toLowerCase(Locale.ROOT)) {
            case "c", "create" -> INSERT;
            case "u", "update" -> UPDATE;
            case "d", "delete" -> DELETE;
            case "r", "read" -> READ;
            case "t", "truncate" -> TRUNCATE;
            default -> UNKNOWN;
        };
    }
}
