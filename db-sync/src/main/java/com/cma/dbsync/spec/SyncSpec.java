package com.cma.dbsync.spec;

import java.util.List;

/** Complete task specification for one db-sync process. */
public record SyncSpec(
        DatabaseType sourceType,
        String sourceJdbcUrl,
        String sourceUser,
        String sourcePassword,
        String sourceDatabase,
        String sourceSchema,
        DatabaseType targetType,
        String targetJdbcUrl,
        String targetUser,
        String targetPassword,
        String targetDatabase,
        String targetSchema,
        List<TableSpec> tables,
        String offsetFile,
        String schemaHistoryFile,
        String statusHost,
        int statusPort,
        int batchSize,
        long commitIntervalMs,
        int targetPoolSize,
        String snapshotMode,
        String slotName,
        String publicationName,
        String topicPrefix,
        long serverId,
        DdlPolicy ddlPolicy,
        String metricsFile,
        long offsetFlushIntervalMs) {

    public SyncSpec {
        tables = List.copyOf(tables);
    }

    public String sourceDefaultQualifier() {
        return sourceType == DatabaseType.MYSQL ? sourceDatabase : sourceSchema;
    }

    public String targetDefaultQualifier() {
        return targetType == DatabaseType.MYSQL ? targetDatabase : targetSchema;
    }

    public String sourceSchemaHistoryFile() {
        return schemaHistoryFile;
    }
}
