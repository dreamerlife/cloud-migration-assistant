package com.cma.dbsync.engine;

import com.cma.dbsync.spec.DatabaseType;
import com.cma.dbsync.spec.JdbcUrl;
import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.spec.TableSpec;

import java.util.Properties;
import java.util.stream.Collectors;

/** Builds Debezium Embedded Engine configuration for MySQL or PostgreSQL. */
public final class DebeziumPropertiesBuilder {

    public static final String MYSQL_CONNECTOR_CLASS = "io.debezium.connector.mysql.MySqlConnector";
    public static final String POSTGRES_CONNECTOR_CLASS = "io.debezium.connector.postgresql.PostgresConnector";
    public static final String FILE_OFFSET_STORAGE = "org.apache.kafka.connect.storage.FileOffsetBackingStore";
    public static final String FILE_SCHEMA_HISTORY = "io.debezium.storage.file.history.FileSchemaHistory";

    private DebeziumPropertiesBuilder() {
    }

    public static Properties build(SyncSpec spec) {
        boolean mysql = spec.sourceType() == DatabaseType.MYSQL;
        Properties p = new Properties();
        p.setProperty("name", "cma-dbsync-" + spec.topicPrefix());
        p.setProperty("connector.class", mysql ? MYSQL_CONNECTOR_CLASS : POSTGRES_CONNECTOR_CLASS);
        p.setProperty("offset.storage", FILE_OFFSET_STORAGE);
        p.setProperty("offset.storage.file.filename", spec.offsetFile());
        p.setProperty("offset.flush.interval.ms", Long.toString(spec.offsetFlushIntervalMs()));
        p.setProperty("offset.flush.timeout.ms", "5000");
        p.setProperty("schema.history.internal", FILE_SCHEMA_HISTORY);
        p.setProperty("schema.history.internal.file.filename", spec.schemaHistoryFile());
        p.setProperty("topic.prefix", spec.topicPrefix());
        p.setProperty("snapshot.mode", spec.snapshotMode());
        p.setProperty("include.schema.changes", "true");
        p.setProperty("decimal.handling.mode", "string");
        p.setProperty("time.precision.mode", "connect");
        p.setProperty("max.batch.size", Integer.toString(spec.batchSize()));
        p.setProperty("poll.interval.ms", Long.toString(spec.commitIntervalMs()));
        p.setProperty("key.converter.schemas.enable", "false");
        p.setProperty("value.converter.schemas.enable", "false");
        p.setProperty("converter.schemas.enable", "false");
        p.setProperty("table.include.list", spec.tables().stream()
                .map(t -> t.qualifiedSource(spec.sourceType(), spec.sourceDefaultQualifier()))
                .collect(Collectors.joining(",")));

        JdbcUrl src = JdbcUrl.parse(spec.sourceJdbcUrl(), spec.sourceType());
        p.setProperty("database.hostname", src.host());
        p.setProperty("database.port", Integer.toString(src.port()));
        p.setProperty("database.user", spec.sourceUser());
        p.setProperty("database.password", spec.sourcePassword() == null ? "" : spec.sourcePassword());
        if (mysql) {
            p.setProperty("database.server.id", Long.toString(spec.serverId()));
            p.setProperty("database.include.list", spec.sourceDatabase());
        } else {
            p.setProperty("database.dbname", spec.sourceDatabase());
            p.setProperty("schema.include.list", spec.sourceSchema());
            p.setProperty("plugin.name", "pgoutput");
            p.setProperty("slot.name", spec.slotName());
            p.setProperty("publication.name", spec.publicationName());
            p.setProperty("publication.autocreate.mode", "filtered");
            p.setProperty("slot.drop.on.stop", "false");
        }
        return p;
    }

    /** Topic destination expected for a table (topicPrefix.qualifier.table). */
    public static String destinationFor(SyncSpec spec, TableSpec table) {
        return spec.topicPrefix() + "." + table.qualifiedSource(spec.sourceType(), spec.sourceDefaultQualifier());
    }
}
