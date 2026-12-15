package com.cma.dbsync.tools;

import com.cma.dbsync.spec.DatabaseType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataGeneratorTest {

    @Test
    void generatesDeterministicCsv(@TempDir Path dir) throws Exception {
        Path csv = dir.resolve("seed.csv");
        DataGenerator.generateCsv(csv, 3);
        List<String> lines = Files.readAllLines(csv);
        assertEquals(3, lines.size());
        assertEquals("1,1,1,1.01,seed-1,1765756800001,2026-12-15 00:00:00.000", lines.get(0));
        assertTrue(lines.get(2).startsWith("3,3,3,3.03,seed-3,"));
        assertThrows(IllegalArgumentException.class, () -> DataGenerator.generateCsv(csv, 0));
    }

    @Test
    void appendParamHandlesQueryStrings() {
        assertEquals("jdbc:mysql://h/db?connectionTimeZone=UTC", DataGenerator.appendParam("jdbc:mysql://h/db", "connectionTimeZone", "UTC"));
        assertEquals("jdbc:mysql://h/db?a=1&connectionTimeZone=UTC",
                DataGenerator.appendParam("jdbc:mysql://h/db?a=1", "connectionTimeZone", "UTC"));
        assertEquals("jdbc:mysql://h/db?connectionTimeZone=UTC",
                DataGenerator.appendParam("jdbc:mysql://h/db?connectionTimeZone=UTC", "connectionTimeZone", "UTC"));
    }

    @Test
    void writeWorkloadValidatesConfigAndSerializesResult(@TempDir Path dir) throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new WriteWorkload(new WriteWorkload.Config(
                DatabaseType.MYSQL, "x", "u", "", "orders", 1, 0, 1, 1, null)));
        assertThrows(IllegalArgumentException.class, () -> new WriteWorkload(new WriteWorkload.Config(
                DatabaseType.MYSQL, "x", "u", "", "orders", 1, 1, 0, 1, null)));
        assertThrows(IllegalArgumentException.class, () -> new WriteWorkload(new WriteWorkload.Config(
                DatabaseType.MYSQL, "x", "u", "", "bad;table", 1, 1, 1, 1, null)));
        WriteWorkload.Result result = new WriteWorkload.Result("mysql", "orders", 10, 100, 1, 1000, 2000, 1000,
                5, 1, 2, 2, 9, 11, 0, false, new long[] {5});
        var json = result.toJson();
        assertEquals(5, json.get("totalOps").asInt());
        assertEquals(1, json.get("ops").get("insert").asInt());
        assertEquals(2, json.get("ops").get("update").asInt());
        assertEquals(2, json.get("ops").get("delete").asInt());
        assertEquals(5.0, json.get("actualOpsPerSecond").asDouble(), 0.0001);
        assertEquals(9, json.get("liveRowsAfter").asInt());
        assertTrue(json.get("interrupted").isBoolean());
        assertEquals(5, json.get("perSecond").get(0).asInt());
        assertEquals("mysql", json.get("dialect").asText());
        WriteWorkload w = new WriteWorkload(new WriteWorkload.Config(
                DatabaseType.MYSQL, "jdbc:mysql://localhost:1/db", "u", "", "orders", 0, 10, 1, 1, null));
        w.requestStop();
    }
}
