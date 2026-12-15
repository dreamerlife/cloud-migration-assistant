package com.cma.dbsync.engine;

import com.cma.dbsync.spec.DatabaseType;
import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.util.TestSpecs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class DebeziumPropertiesBuilderTest {

    @Test
    void buildsMysqlProperties(@TempDir Path dir) {
        SyncSpec spec = TestSpecs.mysql(dir);
        Properties p = DebeziumPropertiesBuilder.build(spec);
        assertEquals("io.debezium.connector.mysql.MySqlConnector", p.getProperty("connector.class"));
        assertEquals("cma-dbsync-cma", p.getProperty("name"));
        assertEquals("org.apache.kafka.connect.storage.FileOffsetBackingStore", p.getProperty("offset.storage"));
        assertEquals(dir.resolve("offsets.dat").toString(), p.getProperty("offset.storage.file.filename"));
        assertEquals("1000", p.getProperty("offset.flush.interval.ms"));
        assertEquals("io.debezium.storage.file.history.FileSchemaHistory", p.getProperty("schema.history.internal"));
        assertEquals(dir.resolve("offsets.dat") + ".history", p.getProperty("schema.history.internal.file.filename"));
        assertEquals("cma", p.getProperty("topic.prefix"));
        assertEquals("no_data", p.getProperty("snapshot.mode"));
        assertEquals("true", p.getProperty("include.schema.changes"));
        assertEquals("string", p.getProperty("decimal.handling.mode"));
        assertEquals("connect", p.getProperty("time.precision.mode"));
        assertEquals("500", p.getProperty("max.batch.size"));
        assertEquals("200", p.getProperty("poll.interval.ms"));
        assertEquals("false", p.getProperty("key.converter.schemas.enable"));
        assertEquals("false", p.getProperty("value.converter.schemas.enable"));
        assertEquals("false", p.getProperty("converter.schemas.enable"));
        assertEquals("srcdb.orders", p.getProperty("table.include.list"));
        assertEquals("127.0.0.1", p.getProperty("database.hostname"));
        assertEquals("3306", p.getProperty("database.port"));
        assertEquals("root", p.getProperty("database.user"));
        assertEquals("pw", p.getProperty("database.password"));
        assertEquals("184054", p.getProperty("database.server.id"));
        assertEquals("srcdb", p.getProperty("database.include.list"));
        assertFalse(p.containsKey("database.dbname"));
        assertEquals("cma.srcdb.orders", DebeziumPropertiesBuilder.destinationFor(spec, spec.tables().get(0)));
    }

    @Test
    void buildsPostgresProperties(@TempDir Path dir) {
        SyncSpec spec = TestSpecs.postgres(dir);
        Properties p = DebeziumPropertiesBuilder.build(spec);
        assertEquals("io.debezium.connector.postgresql.PostgresConnector", p.getProperty("connector.class"));
        assertEquals("cma_test", p.getProperty("topic.prefix"));
        assertEquals("public.orders", p.getProperty("table.include.list"));
        assertEquals("127.0.0.1", p.getProperty("database.hostname"));
        assertEquals("5432", p.getProperty("database.port"));
        assertEquals("srcdb", p.getProperty("database.dbname"));
        assertEquals("public", p.getProperty("schema.include.list"));
        assertEquals("pgoutput", p.getProperty("plugin.name"));
        assertEquals("cma_test", p.getProperty("slot.name"));
        assertEquals("cma_test_pub", p.getProperty("publication.name"));
        assertEquals("filtered", p.getProperty("publication.autocreate.mode"));
        assertEquals("false", p.getProperty("slot.drop.on.stop"));
        assertEquals("cma_test.public.orders", DebeziumPropertiesBuilder.destinationFor(spec, spec.tables().get(0)));
    }
}
