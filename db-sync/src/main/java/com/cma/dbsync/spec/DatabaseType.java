package com.cma.dbsync.spec;

import java.util.Locale;

/** Supported homogeneous database types for incremental sync (DB-03, T0-08). */
public enum DatabaseType {
    MYSQL,
    POSTGRESQL;

    public static DatabaseType parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("database type is required (mysql or postgresql)");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "mysql" -> MYSQL;
            case "postgresql", "postgres", "pg" -> POSTGRESQL;
            default -> throw new IllegalArgumentException("unsupported database type: " + value);
        };
    }

    public int defaultPort() {
        return this == MYSQL ? 3306 : 5432;
    }

    public String defaultSchema() {
        return this == MYSQL ? "" : "public";
    }
}
