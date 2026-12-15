package com.cma.dbsync.spec;

import java.util.Locale;

/** Strategy for DDL / TRUNCATE events seen on the change stream. */
public enum DdlPolicy {
    /** Ignore DDL and TRUNCATE events (counted in metrics); validation scope is homogeneous DML only. */
    IGNORE,
    /** Fail the sync task when a DDL or TRUNCATE event is observed. */
    FAIL;

    public static DdlPolicy parse(String value) {
        if (value == null || value.isBlank()) {
            return IGNORE;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "ignore" -> IGNORE;
            case "fail" -> FAIL;
            default -> throw new IllegalArgumentException("unsupported ddl policy: " + value + " (ignore or fail)");
        };
    }
}
