package com.cma.dbsync.core;

/** JDBC column metadata used for type-aware parameter binding. */
public record ColumnMetadata(String name, int jdbcType, String typeName) {
}
