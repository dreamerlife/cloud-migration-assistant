package com.cma.dbsync.engine;

import com.cma.dbsync.core.TableMetadata;
import com.cma.dbsync.core.TargetTable;
import com.cma.dbsync.spec.DatabaseType;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.ConcurrentHashMap;

/** Caches target table metadata loaded from JDBC. */
public final class TargetMetadataRepository {

    private final DataSource dataSource;
    private final DatabaseType dialect;
    private final ConcurrentHashMap<String, TableMetadata> cache = new ConcurrentHashMap<>();

    public TargetMetadataRepository(DataSource dataSource, DatabaseType dialect) {
        this.dataSource = dataSource;
        this.dialect = dialect;
    }

    public TableMetadata get(TargetTable table) {
        String key = table.qualifier() + "." + table.table();
        return cache.computeIfAbsent(key, k -> {
            try (Connection c = dataSource.getConnection()) {
                return TableMetadataLoader.load(c, dialect, table.qualifier(), table.table());
            } catch (SQLException e) {
                throw new SyncException("failed to load metadata for target table " + key + ": " + e.getMessage(), e);
            }
        });
    }

    public void put(TargetTable table, TableMetadata metadata) {
        cache.put(table.qualifier() + "." + table.table(), metadata);
    }
}
