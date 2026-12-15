package com.cma.dbsync.spec;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpecParsingTest {

    @Test
    void parsesFullJsonSpecWithDefaults(@TempDir Path dir) {
        Path specFile = dir.resolve("task.json");
        String json = """
                {
                  "source": {"type": "mysql", "jdbcUrl": "jdbc:mysql://db1:3306/src?useSSL=false", "user": "u1",
                             "password": "p1", "database": "src"},
                  "target": {"type": "mysql", "jdbcUrl": "jdbc:mysql://db2/src_t", "user": "u2", "password": "p2"},
                  "tables": [
                    {"sourceTable": "orders", "targetTable": "orders_t", "primaryKey": ["id"], "timestampColumn": "src_ts_ms"},
                    {"source": "items", "pk": "id+batch_id"}
                  ],
                  "offsetFile": "%s",
                  "statusPort": 19001,
                  "batchSize": 250,
                  "commitIntervalMs": 150,
                  "targetPoolSize": 6,
                  "snapshotMode": "initial",
                  "ddlPolicy": "fail",
                  "metricsFile": "%s"
                }
                """.formatted(dir.resolve("off.dat"), dir.resolve("metrics.json"));
        SyncSpec spec = SyncSpecParser.parse(new String[] {"--spec", specFile.toString()},
                p -> {
                    try {
                        Files.writeString(specFile, json);
                        return Files.readString(Path.of(p));
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
        assertEquals(DatabaseType.MYSQL, spec.sourceType());
        assertEquals("db1", JdbcUrl.parse(spec.sourceJdbcUrl(), spec.sourceType()).host());
        assertEquals(3306, JdbcUrl.parse(spec.sourceJdbcUrl(), spec.sourceType()).port());
        assertEquals("db2", JdbcUrl.parse(spec.targetJdbcUrl(), spec.targetType()).host());
        assertEquals(3306, JdbcUrl.parse(spec.targetJdbcUrl(), spec.targetType()).port());
        assertEquals("src_t", spec.targetDatabase());
        assertEquals("src", spec.sourceSchema());
        assertEquals("src_t", spec.targetSchema());
        assertEquals(dir.resolve("off.dat").toString(), spec.offsetFile());
        assertEquals(dir.resolve("off.dat") + ".history", spec.schemaHistoryFile());
        assertEquals("127.0.0.1", spec.statusHost());
        assertEquals(19001, spec.statusPort());
        assertEquals(250, spec.batchSize());
        assertEquals(150, spec.commitIntervalMs());
        assertEquals(6, spec.targetPoolSize());
        assertEquals("initial", spec.snapshotMode());
        assertEquals(DdlPolicy.FAIL, spec.ddlPolicy());
        assertEquals("cma_dbsync", spec.slotName());
        assertEquals("cma_dbsync_pub", spec.publicationName());
        assertEquals("cma", spec.topicPrefix());
        assertEquals(184054, spec.serverId());
        assertEquals(1000, spec.offsetFlushIntervalMs());
        assertEquals(2, spec.tables().size());
        TableSpec t0 = spec.tables().get(0);
        assertEquals("orders", t0.sourceTable());
        assertEquals("orders_t", t0.targetTable());
        assertEquals(List.of("id"), t0.primaryKey());
        assertEquals("src_ts_ms", t0.timestampColumn());
        TableSpec t1 = spec.tables().get(1);
        assertEquals(List.of("id", "batch_id"), t1.primaryKey());
        assertEquals("items", t1.targetTableName());
        assertEquals("p2", spec.targetPassword());
        assertEquals("u1", spec.sourceUser());
        assertTrue(spec.metricsFile().endsWith("metrics.json"));
    }

    @Test
    void parsesCliOnlyWithDefaults() {
        SyncSpec spec = SyncSpecParser.parse(new String[] {
                "--source-type", "postgresql", "--source-jdbc", "jdbc:postgresql://s:5432/db", "--source-user", "suser",
                "--target-type", "postgres", "--target-jdbc", "jdbc:postgresql://t/db", "--target-user", "tuser",
                "--target-password", "", "--tables", "orders:orders_2:id+tenant:src_ts_ms",
                "--offset-file", "/tmp/off.dat", "--status-port", "18080"
        }, p -> "");
        assertEquals(DatabaseType.POSTGRESQL, spec.sourceType());
        assertEquals("public", spec.sourceSchema());
        assertEquals("public", spec.targetSchema());
        assertEquals(5432, JdbcUrl.parse(spec.sourceJdbcUrl(), spec.sourceType()).port());
        assertEquals(1, spec.tables().size());
        TableSpec t = spec.tables().get(0);
        assertEquals("orders_2", t.targetTable());
        assertEquals(List.of("id", "tenant"), t.primaryKey());
        assertEquals("src_ts_ms", t.timestampColumn());
        assertEquals("", spec.sourcePassword());
        assertEquals(18080, spec.statusPort());
        assertEquals(500, spec.batchSize());
        assertEquals(200, spec.commitIntervalMs());
        assertEquals(8, spec.targetPoolSize());
        assertEquals("no_data", spec.snapshotMode());
        assertEquals(DdlPolicy.IGNORE, spec.ddlPolicy());
        assertEquals("cma_dbsync_pub", spec.publicationName());
    }

    @Test
    void cliOverridesJsonSpec(@TempDir Path dir) {
        String json = """
                {
                  "source": {"type": "mysql", "jdbcUrl": "jdbc:mysql://s/db", "user": "u", "password": "p"},
                  "target": {"type": "mysql", "jdbcUrl": "jdbc:mysql://t/db", "user": "u", "password": "p"},
                  "tables": [{"sourceTable": "a", "primaryKey": ["id"]}],
                  "offsetFile": "/tmp/a.dat"
                }
                """;
        SyncSpec spec = SyncSpecParser.parse(new String[] {
                "--spec", "x.json", "--batch-size", "100", "--commit-interval-ms", "50",
                "--target-pool-size", "3", "--status-port", "9999", "--ddl-policy", "fail",
                "--tables", "b::id, c:d:id+k", "--offset-file", dir.resolve("o.dat").toString(),
                "--offset-flush-interval-ms", "250"
        }, p -> json);
        assertEquals(100, spec.batchSize());
        assertEquals(50, spec.commitIntervalMs());
        assertEquals(3, spec.targetPoolSize());
        assertEquals(9999, spec.statusPort());
        assertEquals(DdlPolicy.FAIL, spec.ddlPolicy());
        assertEquals(2, spec.tables().size());
        assertEquals("b", spec.tables().get(0).sourceTableName());
        assertEquals(null, spec.tables().get(0).targetTable());
        assertEquals("b", spec.tables().get(0).targetTableName());
        assertEquals("d", spec.tables().get(1).targetTable());
        assertEquals(List.of("id", "k"), spec.tables().get(1).primaryKey());
        assertEquals(dir.resolve("o.dat").toString(), spec.offsetFile());
        assertEquals(250, spec.offsetFlushIntervalMs());
    }

    @Test
    void tableEntryAsCompactStringWorks() {
        SyncSpec spec = SyncSpecParser.parseJson("""
                {
                  "source": {"type": "mysql", "jdbcUrl": "jdbc:mysql://s/db", "user": "u", "password": "p"},
                  "target": {"type": "mysql", "jdbcUrl": "jdbc:mysql://t/db", "user": "u", "password": "p"},
                  "tables": ["orders:orders2:id"],
                  "offsetFile": "/tmp/o.dat"
                }
                """);
        assertEquals("orders2", spec.tables().get(0).targetTable());
        assertEquals(List.of("id"), spec.tables().get(0).primaryKey());
    }

    @Test
    void rejectsInvalidSpecs() {
        String base = """
                "source": {"type": "%s", "jdbcUrl": "jdbc:%s://s/db", "user": "u", "password": "p"},
                "target": {"type": "%s", "jdbcUrl": "jdbc:%s://t/db", "user": "u", "password": "p"},
                "tables": %s, "offsetFile": "/tmp/o.dat" %s
                """;
        String mysql = "mysql";
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql, "[]", "") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, "postgresql", "postgresql",
                        "[{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]}]", "") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql,
                        "[{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]}]", ", \"batchSize\": 0") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql,
                        "[{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]}]", ", \"commitIntervalMs\": 0") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql,
                        "[{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]}]", ", \"targetPoolSize\": 0") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql,
                        "[{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]}]", ", \"snapshotMode\": \"bogus\"") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql,
                        "[{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]}]", ", \"ddlPolicy\": \"bogus\"") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql,
                        "[{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]},{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]}]",
                        "") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql,
                        "[{\"sourceTable\":\"a\",\"primaryKey\":[\"1bad\"]}]", "") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql,
                        "[{\"sourceTable\":\"a\"}]", "") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql,
                        "[{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]}]", ", \"statusPort\": 70000") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{" + base.formatted(mysql, mysql, mysql, mysql,
                        "[{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]}]", ", \"serverId\": 0") + "}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson(
                "{\"source\":{\"type\":\"mysql\",\"jdbcUrl\":\"bad\",\"user\":\"u\"},"
                        + "\"target\":{\"type\":\"mysql\",\"jdbcUrl\":\"jdbc:mysql://t/db\",\"user\":\"u\"},"
                        + "\"tables\":[{\"sourceTable\":\"a\",\"primaryKey\":[\"id\"]}],\"offsetFile\":\"/tmp/o\"}"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson("not json"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parseJson("[]"));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parse(new String[] {"--unknown", "x"}, p -> ""));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parse(new String[] {"--batch-size"}, p -> ""));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parse(new String[] {"positional"}, p -> ""));
        assertThrows(IllegalArgumentException.class,
                () -> SyncSpecParser.parse(new String[] {"--spec", "missing.json"}, p -> {
                    throw new IllegalArgumentException("cannot read");
                }));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parse(new String[] {
                "--source-type", "mysql", "--source-jdbc", "jdbc:mysql://s/db", "--source-user", "u",
                "--target-type", "mysql", "--target-jdbc", "jdbc:mysql://t/db", "--target-user", "u",
                "--tables", "a:id", "--offset-file", "/tmp/o"
        }, p -> ""));
        assertThrows(IllegalArgumentException.class, () -> SyncSpecParser.parse(new String[] {
                "--source-type", "mysql", "--source-jdbc", "jdbc:mysql://s/db", "--source-user", "u",
                "--target-type", "mysql", "--target-jdbc", "jdbc:mysql://t/db", "--target-user", "u",
                "--tables", "a::id+id2+id", "--offset-file", "/tmp/o", "--source-jdbc", "x"
        }, p -> ""));
    }

    @Test
    void parsesSpecFileFromDisk(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("spec.json");
        Files.writeString(f, """
                {
                  "source": {"type": "mysql", "jdbcUrl": "jdbc:mysql://s/db", "user": "u", "password": "p"},
                  "target": {"type": "mysql", "jdbcUrl": "jdbc:mysql://t/db", "user": "u", "password": "p"},
                  "tables": [{"sourceTable": "orders", "primaryKey": ["id"]}],
                  "offsetFile": "/tmp/o.dat"
                }
                """);
        SyncSpec spec = SyncSpecParser.parse(new String[] {"--spec", f.toString()});
        assertEquals("orders", spec.tables().get(0).sourceTable());
        assertFalse(spec.offsetFile().isBlank());
    }
}
