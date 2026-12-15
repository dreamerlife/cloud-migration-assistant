package com.cma.dbsync.engine;

import com.cma.dbsync.core.ColumnMetadata;
import com.cma.dbsync.core.TableMetadata;
import com.cma.dbsync.spec.DatabaseType;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Loads ordered target table column metadata through JDBC DatabaseMetaData. */
public final class TableMetadataLoader {

    private TableMetadataLoader() {
    }

    public static TableMetadata load(Connection connection, DatabaseType dialect, String qualifier, String table)
            throws SQLException {
        DatabaseMetaData md = connection.getMetaData();
        List<ColumnRow> rows = new ArrayList<>();
        if (dialect == DatabaseType.MYSQL) {
            String catalog = qualifier == null || qualifier.isBlank() ? connection.getCatalog() : qualifier;
            readColumns(md.getColumns(catalog, null, table, "%"), table, rows);
            if (rows.isEmpty() && connection.getCatalog() != null) {
                readColumns(md.getColumns(connection.getCatalog(), null, table, "%"), table, rows);
            }
        } else {
            String schema = qualifier == null || qualifier.isBlank() ? "public" : qualifier;
            readColumns(md.getColumns(null, schema, table, "%"), table, rows);
            if (rows.isEmpty()) {
                readColumns(md.getColumns(connection.getCatalog(), schema, table, "%"), table, rows);
            }
        }
        if (rows.isEmpty()) {
            throw new SQLException("target table metadata not found: "
                    + (qualifier == null || qualifier.isBlank() ? table : qualifier + "." + table));
        }
        rows.sort(Comparator.comparingInt(r -> r.ordinal));
        List<ColumnMetadata> columns = rows.stream()
                .map(r -> new ColumnMetadata(r.name, r.jdbcType, r.typeName))
                .toList();
        return new TableMetadata(columns);
    }

    private static void readColumns(ResultSet rs, String table, List<ColumnRow> rows) throws SQLException {
        try (rs) {
            while (rs.next()) {
                String tableName = rs.getString("TABLE_NAME");
                if (tableName != null && !tableName.equalsIgnoreCase(table)) {
                    continue;
                }
                int ordinal = 0;
                try {
                    ordinal = rs.getInt("ORDINAL_POSITION");
                } catch (SQLException ignored) {
                    // driver without ORDINAL_POSITION uses result set order
                }
                ordinal = ordinal == 0 ? rows.size() + 1 : ordinal;
                rows.add(new ColumnRow(ordinal, rs.getString("COLUMN_NAME"), rs.getInt("DATA_TYPE"),
                        rs.getString("TYPE_NAME")));
            }
        }
    }

    private record ColumnRow(int ordinal, String name, int jdbcType, String typeName) {
    }
}
