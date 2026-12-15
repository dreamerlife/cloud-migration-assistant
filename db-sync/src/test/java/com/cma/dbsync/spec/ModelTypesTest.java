package com.cma.dbsync.spec;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelTypesTest {

    @Test
    void databaseTypeParsingAndDefaults() {
        assertEquals(DatabaseType.MYSQL, DatabaseType.parse("MySQL"));
        assertEquals(DatabaseType.POSTGRESQL, DatabaseType.parse("postgres"));
        assertEquals(DatabaseType.POSTGRESQL, DatabaseType.parse("pg"));
        assertEquals(DatabaseType.POSTGRESQL, DatabaseType.parse("PostgreSQL"));
        assertEquals(3306, DatabaseType.MYSQL.defaultPort());
        assertEquals(5432, DatabaseType.POSTGRESQL.defaultPort());
        assertEquals("", DatabaseType.MYSQL.defaultSchema());
        assertEquals("public", DatabaseType.POSTGRESQL.defaultSchema());
        assertThrows(IllegalArgumentException.class, () -> DatabaseType.parse("oracle"));
        assertThrows(IllegalArgumentException.class, () -> DatabaseType.parse(" "));
        assertThrows(IllegalArgumentException.class, () -> DatabaseType.parse(null));
    }

    @Test
    void jdbcUrlParsing() {
        JdbcUrl m = JdbcUrl.parse("jdbc:mysql://localhost:3307/srcdb?useSSL=false&x=1", DatabaseType.MYSQL);
        assertEquals("localhost", m.host());
        assertEquals(3307, m.port());
        assertEquals("srcdb", m.database());

        JdbcUrl p = JdbcUrl.parse("jdbc:postgresql://db.example.com/testdb?sslmode=disable", DatabaseType.POSTGRESQL);
        assertEquals("db.example.com", p.host());
        assertEquals(5432, p.port());
        assertEquals("testdb", p.database());

        JdbcUrl v6 = JdbcUrl.parse("jdbc:mysql://[::1]:3306/db", DatabaseType.MYSQL);
        assertEquals("::1", v6.host());
        assertEquals(3306, v6.port());
        JdbcUrl v6NoPort = JdbcUrl.parse("jdbc:mysql://[::1]/db", DatabaseType.MYSQL);
        assertEquals("::1", v6NoPort.host());
        assertEquals(3306, v6NoPort.port());

        assertThrows(IllegalArgumentException.class,
                () -> JdbcUrl.parse("jdbc:postgresql://localhost/db", DatabaseType.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:mysql://localhost:abc/db", DatabaseType.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:mysql://localhost:99999/db", DatabaseType.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:mysql:///db", DatabaseType.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:mysql://localhost/", DatabaseType.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:mysql://[::1:3306/db", DatabaseType.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:mysql://[::1]x/db", DatabaseType.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse(null, DatabaseType.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:mysql://@host/db", DatabaseType.MYSQL));
        assertThrows(IllegalArgumentException.class, () -> JdbcUrl.parse("jdbc:mysql://host:0/db", DatabaseType.MYSQL));
    }

    @Test
    void tableSpecQualificationAndMapping() {
        TableSpec t = new TableSpec("src_db.orders", "tgt_schema.orders_t", List.of("id", "tenant_id"), "src_ts_ms");
        assertEquals("src_db", t.sourceQualifier(DatabaseType.MYSQL, "fallback"));
        assertEquals("orders", t.sourceTableName());
        assertEquals("tgt_schema", t.targetQualifier(DatabaseType.POSTGRESQL, "public"));
        assertEquals("orders_t", t.targetTableName());
        assertEquals("src_db.orders", t.qualifiedSource(DatabaseType.MYSQL, "fallback"));
        assertEquals("tgt_schema.orders_t", t.qualifiedTarget(DatabaseType.POSTGRESQL, "public"));
        assertTrue(t.isPrimaryKey("TENANT_ID"));
        assertFalse(t.isPrimaryKey("note"));
        assertNotNull(t.timestampColumn());

        TableSpec simple = TableSpec.of("orders", null, List.of("id"), null);
        assertEquals("public", simple.sourceQualifier(DatabaseType.POSTGRESQL, "public"));
        assertEquals("", simple.sourceQualifier(DatabaseType.MYSQL, ""));
        assertEquals("public.orders", simple.qualifiedSource(DatabaseType.POSTGRESQL, "public"));
        assertEquals("orders", simple.targetTableName());
        assertEquals("tgtdb", simple.targetQualifier(DatabaseType.MYSQL, "tgtdb"));
        assertEquals("tgtdb.orders", simple.qualifiedTarget(DatabaseType.MYSQL, "tgtdb"));
        assertNull(simple.timestampColumn());
    }

    @Test
    void tableSpecValidationAndCompactParsing() {
        assertThrows(IllegalArgumentException.class, () -> TableSpec.of("", null, List.of("id"), null));
        assertThrows(IllegalArgumentException.class, () -> TableSpec.of("t", null, List.of(), null));
        assertThrows(IllegalArgumentException.class, () -> TableSpec.of("t", null, List.of(" "), null));
        TableSpec compact = TableSpec.parseCompact("src.orders:tgt.orders_t:a+b:ts");
        assertEquals("src.orders", compact.sourceTable());
        assertEquals("tgt.orders_t", compact.targetTable());
        assertEquals(List.of("a", "b"), compact.primaryKey());
        assertEquals("ts", compact.timestampColumn());
        TableSpec compactNoTs = TableSpec.parseCompact("orders::id");
        assertNull(compactNoTs.targetTable());
        assertEquals("orders", compactNoTs.targetTableName());
        assertThrows(IllegalArgumentException.class, () -> TableSpec.parseCompact(""));
        assertThrows(IllegalArgumentException.class, () -> TableSpec.parseCompact("orders"));
        assertThrows(IllegalArgumentException.class, () -> TableSpec.parseCompact("orders::"));
        assertThrows(IllegalArgumentException.class, () -> TableSpec.parseCompact("a:b:c:d:e"));
    }

    @Test
    void ddlPolicyParsing() {
        assertEquals(DdlPolicy.IGNORE, DdlPolicy.parse(null));
        assertEquals(DdlPolicy.IGNORE, DdlPolicy.parse(" "));
        assertEquals(DdlPolicy.IGNORE, DdlPolicy.parse("ignore"));
        assertEquals(DdlPolicy.FAIL, DdlPolicy.parse("FAIL"));
        assertThrows(IllegalArgumentException.class, () -> DdlPolicy.parse("drop"));
    }
}
