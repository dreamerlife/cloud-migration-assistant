package com.cma.dbsync.core;

import com.cma.dbsync.spec.SyncSpec;
import com.cma.dbsync.spec.TableSpec;
import com.cma.dbsync.util.TestSpecs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventParserTest {

    @Test
    void routesDestinationsAndSourceFields(@TempDir Path dir) {
        SyncSpec mysql = TestSpecs.mysql(dir);
        TableRouter router = new TableRouter(mysql.tables(), mysql.sourceType(), mysql.sourceDefaultQualifier(), "cma");
        TableSpec t = router.route("cma.srcdb.orders");
        assertNotNull(t);
        assertEquals("orders", t.sourceTable());
        assertEquals(t, router.route("srcdb.orders"));
        assertEquals(t, router.route("x.srcdb.orders"));
        assertEquals(t, router.route("orders"));
        assertNull(router.route("cma.srcdb.other"));
        assertNull(router.route(null));
        assertNull(router.route(""));
        assertThrows(IllegalArgumentException.class, () -> router.routeOrThrow("nope"));
        assertEquals(t, router.routeFromSourceFields("srcdb", "orders"));
        assertNull(router.routeFromSourceFields("public", "orders"));
        assertEquals(t, router.routeFromSourceFields(null, "orders"));
        assertNull(router.routeFromSourceFields("x", "missing"));
        assertNull(router.routeFromSourceFields("x", null));
    }

    @Test
    void ambiguousUnqualifiedDestinationFails(@TempDir Path dir) {
        SyncSpec spec = com.cma.dbsync.spec.SyncSpecParser.parseJson("""
                {
                  "source": {"type": "postgresql", "jdbcUrl": "jdbc:postgresql://s/db", "user": "u", "password": "p"},
                  "target": {"type": "postgresql", "jdbcUrl": "jdbc:postgresql://t/db", "user": "u", "password": "p"},
                  "tables": [
                    {"sourceTable": "a.orders", "primaryKey": ["id"]},
                    {"sourceTable": "b.orders", "primaryKey": ["id"]}
                  ],
                  "offsetFile": "/tmp/o.dat"
                }
                """);
        TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(), "cma");
        assertEquals("a.orders", router.route("cma.a.orders").sourceTable());
        assertEquals("b.orders", router.route("cma.b.orders").sourceTable());
        assertThrows(IllegalArgumentException.class, () -> router.route("cma.orders"));
        assertEquals("a.orders", router.routeFromSourceFields("a", "orders").sourceTable());
    }

    @Test
    void parsesInsertUsingRowTimestampColumn(@TempDir Path dir) {
        SyncSpec spec = TestSpecs.mysql(dir);
        TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(), "cma");
        DebeziumEventParser parser = new DebeziumEventParser(router, spec);
        String key = "{\"id\":1}";
        String value = """
                {"before":null,"after":{"id":1,"note":"hi","src_ts_ms":1000,"updated_at":"2026-12-15T00:00:00Z"},
                 "source":{"db":"srcdb","table":"orders","ts_ms":900},"op":"c","ts_ms":950}
                """;
        ParsedEvent e = parser.parse(key, value, "cma.srcdb.orders", 5_000L);
        assertEquals(EventKind.INSERT, e.kind());
        assertTrue(e.isDml());
        assertNull(e.ddlStatement());
        ChangeRecord c = e.change();
        assertEquals(EventKind.INSERT, c.operation());
        assertEquals(1000L, c.sourceTsMs());
        assertEquals("hi", c.row().get("note"));
        assertNull(c.key());
        assertEquals("cma.srcdb.orders", c.destination());
        assertFalse(c.isDelete());
    }

    @Test
    void updateFallsBackToEnvelopeTimestampWhenRowTimestampMissing(@TempDir Path dir) {
        SyncSpec spec = TestSpecs.mysql(dir);
        TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(), "cma");
        DebeziumEventParser parser = new DebeziumEventParser(router, spec);
        String value = """
                {"before":{"id":1},"after":{"id":1,"note":"new"},"source":{"db":"srcdb","table":"orders","ts_ms":1234},"op":"u"}
                """;
        ParsedEvent e = parser.parse("{\"id\":1}", value, "cma.srcdb.orders", 9_000L);
        assertEquals(EventKind.UPDATE, e.kind());
        assertEquals(1234L, e.change().sourceTsMs());
        ParsedEvent noTs = parser.parse("{\"id\":1}",
                "{\"after\":{\"id\":1},\"source\":{\"db\":\"srcdb\",\"table\":\"orders\"},\"op\":\"u\"}",
                "cma.srcdb.orders", 9_000L);
        assertEquals(9_000L, noTs.change().sourceTsMs());
    }

    @Test
    void parsesDeleteWithKeyAndUsesEnvelopeTimestamp(@TempDir Path dir) {
        SyncSpec spec = TestSpecs.mysql(dir);
        TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(), "cma");
        DebeziumEventParser parser = new DebeziumEventParser(router, spec);
        String value = """
                {"before":{"id":7,"note":"old","src_ts_ms":1},"after":null,
                 "source":{"db":"srcdb","table":"orders","ts_ms":2222},"op":"d","ts_ms":2200}
                """;
        ParsedEvent e = parser.parse("{\"id\":7}", value, "cma.srcdb.orders", 9_000L);
        assertEquals(EventKind.DELETE, e.kind());
        ChangeRecord c = e.change();
        assertTrue(c.isDelete());
        assertNull(c.row());
        assertEquals(Map.of("id", 7L), c.key());
        assertEquals(2222L, c.sourceTsMs());
        ParsedEvent noBefore = parser.parse(null,
                "{\"after\":null,\"before\":{\"id\":8},\"source\":{\"db\":\"srcdb\",\"table\":\"orders\",\"ts_ms\":5},\"op\":\"d\"}",
                "cma.srcdb.orders", 9_000L);
        assertEquals(Map.of("id", 8L), noBefore.change().key());
        ParsedEvent noSourceTables = parser.parse("{\"id\":9}",
                "{\"before\":{\"id\":9},\"source\":{\"db\":\"srcdb\",\"table\":\"orders\",\"ts_ms\":5},\"op\":\"d\"}",
                "some.other.topic", 9_000L);
        assertEquals("orders", noSourceTables.change().table().sourceTable());
    }

    @Test
    void parsesReadEventAndCompositeKeyValidation(@TempDir Path dir) {
        SyncSpec spec = TestSpecs.postgres(dir);
        TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(), spec.topicPrefix());
        DebeziumEventParser parser = new DebeziumEventParser(router, spec);
        String value = """
                {"before":null,"after":{"id":3,"note":"r","src_ts_ms":1},
                 "source":{"schema":"public","table":"orders","ts_ms":555},"op":"r","ts_ms":544}
                """;
        ParsedEvent e = parser.parse("{\"id\":3}", value, "cma_test.public.orders", 1L);
        assertEquals(EventKind.READ, e.kind());
        assertEquals(555L, e.change().sourceTsMs());
        assertThrows(IllegalArgumentException.class, () -> parser.parse(null,
                "{\"after\":{\"note\":\"x\"},\"source\":{\"schema\":\"public\",\"table\":\"orders\",\"ts_ms\":1},\"op\":\"c\"}",
                "cma_test.public.orders", 1L));
        assertThrows(IllegalArgumentException.class, () -> parser.parse(null,
                "{\"after\":null,\"source\":{\"schema\":\"public\",\"table\":\"orders\"},\"op\":\"c\"}",
                "cma_test.public.orders", 1L));
        assertThrows(IllegalArgumentException.class, () -> parser.parse(null,
                "{\"after\":{\"id\":1},\"source\":{},\"op\":\"c\"}", "cma.unknown.table", 1L));
    }

    @Test
    void classifiesTombstoneDdlTruncateAndUnknown(@TempDir Path dir) {
        SyncSpec spec = TestSpecs.mysql(dir);
        TableRouter router = new TableRouter(spec.tables(), spec.sourceType(), spec.sourceDefaultQualifier(), "cma");
        DebeziumEventParser parser = new DebeziumEventParser(router, spec);
        assertEquals(EventKind.TOMBSTONE, parser.parse("{}", null, "cma.srcdb.orders", 1L).kind());
        assertEquals(EventKind.TOMBSTONE, parser.parse("{}", "null", "cma.srcdb.orders", 1L).kind());
        ParsedEvent ddl = parser.parse("{}", "{\"ddl\":\"ALTER TABLE orders ADD COLUMN x INT\",\"tableChanges\":[]}",
                "cma", 1L);
        assertEquals(EventKind.DDL, ddl.kind());
        assertEquals("ALTER TABLE orders ADD COLUMN x INT", ddl.ddlStatement());
        assertEquals(EventKind.DDL, parser.parse(null, "{\"tableChanges\":[]}", "cma", 1L).kind());
        ParsedEvent trunc = parser.parse("{}", "{\"op\":\"t\",\"ddl\":\"TRUNCATE orders\"}", "cma", 1L);
        assertEquals(EventKind.TRUNCATE, trunc.kind());
        assertEquals("TRUNCATE orders", trunc.ddlStatement());
        assertEquals("TRUNCATE", parser.parse("{}", "{\"op\":\"t\"}", "cma", 1L).ddlStatement());
        assertEquals(EventKind.UNKNOWN, parser.parse("{}", "{\"noop\":true}", "cma", 1L).kind());
        assertEquals(EventKind.UNKNOWN, parser.parse("{}", "{\"op\":\"z\"}", "cma", 1L).kind());
        assertEquals(EventKind.UNKNOWN, parser.parse("{}", "[1,2]", "cma", 1L).kind());
        assertEquals(EventKind.UNKNOWN, parser.parse("{}", "not-json", "cma", 1L).kind());
    }
}
