package com.cma.dbsync.core;

import com.cma.dbsync.spec.DatabaseType;
import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.spec.TableSpec;
import com.cma.dbsync.util.TestSpecs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlAndKeyTest {

    @Test
    void mysqlUpsertAndDeleteSql() {
        TargetTable t = new TargetTable(DatabaseType.MYSQL, "tgtdb", "orders");
        String upsert = SqlBuilder.upsertSql(DatabaseType.MYSQL, t, List.of("id", "amount", "note"), List.of("id"));
        assertEquals("INSERT INTO `tgtdb`.`orders` (`id`, `amount`, `note`) VALUES (?, ?, ?) "
                + "ON DUPLICATE KEY UPDATE `amount`=VALUES(`amount`), `note`=VALUES(`note`)", upsert);
        String delete = SqlBuilder.deleteSql(DatabaseType.MYSQL, t, List.of("id"));
        assertEquals("DELETE FROM `tgtdb`.`orders` WHERE `id`=?", delete);
    }

    @Test
    void postgresUpsertAndCompositeDeleteSql() {
        TargetTable t = new TargetTable(DatabaseType.POSTGRESQL, "public", "orders");
        String upsert = SqlBuilder.upsertSql(DatabaseType.POSTGRESQL, t, List.of("tenant_id", "id", "payload"), List.of("id", "tenant_id"));
        assertEquals("INSERT INTO \"public\".\"orders\" (\"tenant_id\", \"id\", \"payload\") VALUES (?, ?, ?) "
                + "ON CONFLICT (\"id\", \"tenant_id\") DO UPDATE SET \"payload\"=EXCLUDED.\"payload\"", upsert);
        String delete = SqlBuilder.deleteSql(DatabaseType.POSTGRESQL, t, List.of("id", "tenant_id"));
        assertEquals("DELETE FROM \"public\".\"orders\" WHERE \"id\"=? AND \"tenant_id\"=?", delete);
    }

    @Test
    void keyOnlyTablesAndUnqualifiedTarget() {
        TargetTable mysqlNoQualifier = new TargetTable(DatabaseType.MYSQL, "", "kv");
        assertEquals("INSERT INTO `kv` (`id`) VALUES (?) ON DUPLICATE KEY UPDATE `id`=VALUES(`id`)",
                SqlBuilder.upsertSql(DatabaseType.MYSQL, mysqlNoQualifier, List.of("id"), List.of("id")));
        TargetTable pg = new TargetTable(DatabaseType.POSTGRESQL, null, "kv");
        assertEquals("INSERT INTO \"kv\" (\"id\") VALUES (?) ON CONFLICT (\"id\") DO NOTHING",
                SqlBuilder.upsertSql(DatabaseType.POSTGRESQL, pg, List.of("id"), List.of("id")));
        assertEquals("DELETE FROM \"kv\" WHERE \"id\"=?", SqlBuilder.deleteSql(DatabaseType.POSTGRESQL, pg, List.of("id")));
    }

    @Test
    void sqlValidationRejectsBadInput() {
        TargetTable t = new TargetTable(DatabaseType.MYSQL, "db", "t");
        assertThrows(IllegalArgumentException.class, () -> SqlBuilder.quoteIdentifier(DatabaseType.MYSQL, "bad-name"));
        assertThrows(IllegalArgumentException.class, () -> SqlBuilder.quoteIdentifier(DatabaseType.MYSQL, "bad;drop"));
        assertThrows(IllegalArgumentException.class, () -> SqlBuilder.upsertSql(DatabaseType.MYSQL, t, List.of(), List.of("id")));
        assertThrows(IllegalArgumentException.class, () -> SqlBuilder.upsertSql(DatabaseType.MYSQL, t, List.of("a"), List.of()));
        assertThrows(IllegalArgumentException.class, () -> SqlBuilder.upsertSql(DatabaseType.MYSQL, t, List.of("a"), List.of("id")));
        assertThrows(IllegalArgumentException.class, () -> SqlBuilder.deleteSql(DatabaseType.MYSQL, t, List.of()));
        assertEquals("`db`.`t`", SqlBuilder.qualifiedTable(t));
    }

    @Test
    void keyMapperExtractsInConfiguredOrderCaseInsensitively() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("ID", 7L);
        row.put("Tenant_Id", "t1");
        LinkedHashMap<String, Object> key = KeyMapper.extract(List.of("tenant_id", "id"), row);
        assertEquals(List.of("tenant_id", "id"), List.copyOf(key.keySet()));
        assertEquals("t1", key.get("tenant_id"));
        assertEquals(7L, key.get("id"));
        assertThrows(IllegalArgumentException.class, () -> KeyMapper.extract(List.of("id", "missing"), row));
        row.put("Nullable", null);
        assertThrows(IllegalArgumentException.class, () -> KeyMapper.extract(List.of("Nullable"), row));
        assertThrows(IllegalArgumentException.class, () -> KeyMapper.extract(List.of("id"), null));
    }

    @Test
    void sqlPlannerPlansUpsertDeleteAndTargetMapping(@TempDir Path dir) {
        SyncSpec mysql = TestSpecs.mysql(dir);
        SqlPlanner planner = new SqlPlanner(mysql);
        TableSpec table = mysql.tables().get(0);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1L);
        row.put("note", "a");
        ChangeRecord insert = new ChangeRecord(table, EventKind.INSERT, row, null, 100L, "cma.srcdb.orders");
        PlannedStatement up = planner.plan(insert);
        assertEquals(List.of("id", "note"), up.parameterColumns());
        assertTrue(up.sql().startsWith("INSERT INTO `tgtdb`.`orders`"));
        assertEquals(1L, up.values().get("id"));

        Map<String, Object> key = new LinkedHashMap<>();
        key.put("id", 1L);
        ChangeRecord delete = new ChangeRecord(table, EventKind.DELETE, null, key, 100L, "cma.srcdb.orders");
        PlannedStatement del = planner.plan(delete);
        assertEquals(List.of("id"), del.parameterColumns());
        assertEquals("DELETE FROM `tgtdb`.`orders` WHERE `id`=?", del.sql());

        ChangeRecord read = new ChangeRecord(table, EventKind.READ, row, null, 100L, "d");
        assertEquals(EventKind.READ, read.operation());
        assertTrue(!read.isDelete());
        assertTrue(planner.plan(read).sql().startsWith("INSERT INTO"));

        ChangeRecord bad = new ChangeRecord(table, EventKind.DELETE, null, Map.of(), 1L, "d");
        assertThrows(IllegalArgumentException.class, () -> planner.plan(bad));
        ChangeRecord emptyRow = new ChangeRecord(table, EventKind.UPDATE, Map.of(), null, 1L, "d");
        assertThrows(IllegalArgumentException.class, () -> planner.plan(emptyRow));
        assertTrue(planner.targetTable(table).qualifier().equals("tgtdb"));
    }

    @Test
    void sqlPlannerSupportsTargetTableOverride() {
        SyncSpec spec = com.cma.dbsync.spec.SyncSpecParser.parseJson("""
                {
                  "source": {"type": "postgresql", "jdbcUrl": "jdbc:postgresql://s/db", "user": "u", "password": "p"},
                  "target": {"type": "postgresql", "jdbcUrl": "jdbc:postgresql://t/db", "user": "u", "password": "p"},
                  "tables": [{"sourceTable": "src.orders", "targetTable": "dst.orders_t", "primaryKey": ["id"]}],
                  "offsetFile": "/tmp/o.dat"
                }
                """);
        SqlPlanner planner = new SqlPlanner(spec);
        TableSpec table = spec.tables().get(0);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1L);
        row.put("v", "x");
        ChangeRecord rec = new ChangeRecord(table, EventKind.INSERT, row, null, 0L, "cma");
        assertEquals("INSERT INTO \"dst\".\"orders_t\" (\"id\", \"v\") VALUES (?, ?) ON CONFLICT (\"id\") DO UPDATE SET \"v\"=EXCLUDED.\"v\"",
                planner.plan(rec).sql());
    }

    @Test
    void batchPolicyTriggersOnSizeOrInterval() {
        BatchPolicy p = new BatchPolicy(10, 200);
        assertTrue(!p.shouldCommit(0, 999));
        assertTrue(!p.shouldCommit(9, 199));
        assertTrue(p.shouldCommit(10, 0));
        assertTrue(p.shouldCommit(1, 200));
        assertTrue(p.shouldCommit(11, 0));
        assertThrows(IllegalArgumentException.class, () -> new BatchPolicy(0, 100));
        assertThrows(IllegalArgumentException.class, () -> new BatchPolicy(10, 0));
    }
}
