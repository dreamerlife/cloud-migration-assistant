package com.cma.dbsync.core;

import com.cma.dbsync.spec.DatabaseType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ValueConverterTest {

    private static ColumnMetadata col(int type, String typeName) {
        return new ColumnMetadata("c", type, typeName);
    }

    @Test
    void convertsBasicTypes() {
        assertEquals(12, ValueConverter.convert(DatabaseType.MYSQL, col(Types.INTEGER, "INT"), 12L));
        assertEquals(12L, ValueConverter.convert(DatabaseType.MYSQL, col(Types.BIGINT, "BIGINT"), "12"));
        assertEquals(true, ValueConverter.convert(DatabaseType.MYSQL, col(Types.BIT, "BIT"), 1));
        assertEquals(false, ValueConverter.convert(DatabaseType.MYSQL, col(Types.BOOLEAN, "BOOL"), "false"));
        assertEquals(new BigDecimal("12.30"), ValueConverter.convert(DatabaseType.MYSQL, col(Types.DECIMAL, "DECIMAL"), "12.30"));
        assertEquals(new BigDecimal("12.30"), ValueConverter.convert(DatabaseType.MYSQL, col(Types.NUMERIC, "NUMERIC"), new BigDecimal("12.30")));
        assertEquals(1.5d, ValueConverter.convert(DatabaseType.POSTGRESQL, col(Types.DOUBLE, "float8"), "1.5"));
        assertEquals("abc", ValueConverter.convert(DatabaseType.MYSQL, col(Types.VARCHAR, "VARCHAR"), "abc"));
        assertEquals("5", ValueConverter.convert(DatabaseType.MYSQL, col(Types.VARCHAR, "VARCHAR"), 5L));
        assertNull(ValueConverter.convert(DatabaseType.MYSQL, col(Types.VARCHAR, "VARCHAR"), null));
        assertEquals("raw", ValueConverter.convert(DatabaseType.MYSQL, col(Types.OTHER, "other"), "raw"));
    }

    @Test
    void convertsBinaryBooleanEdgeCases() {
        assertArrayEquals(new byte[] {1, 2, 3}, (byte[]) ValueConverter.convert(DatabaseType.MYSQL,
                col(Types.VARBINARY, "VARBINARY"), "AQID"));
        assertArrayEquals(new byte[] {9}, (byte[]) ValueConverter.convert(DatabaseType.MYSQL,
                col(Types.BLOB, "BLOB"), new byte[] {9}));
        assertEquals(true, ValueConverter.convert(DatabaseType.MYSQL, col(Types.BOOLEAN, "BOOL"), true));
        assertEquals(true, ValueConverter.convert(DatabaseType.MYSQL, col(Types.BOOLEAN, "BOOL"), "t"));
        assertEquals(false, ValueConverter.convert(DatabaseType.MYSQL, col(Types.BOOLEAN, "BOOL"), 0));
        assertThrows(IllegalArgumentException.class,
                () -> ValueConverter.convert(DatabaseType.MYSQL, col(Types.BOOLEAN, "BOOL"), "maybe"));
        assertEquals(1, ValueConverter.convert(DatabaseType.MYSQL, col(Types.INTEGER, "INT"), true));
    }

    @Test
    void convertsDatesAndTimes() {
        java.sql.Date d = (java.sql.Date) ValueConverter.convert(DatabaseType.MYSQL,
                col(Types.DATE, "DATE"), "2026-12-15");
        assertEquals("2026-12-15", d.toString());
        java.sql.Date fromDays = (java.sql.Date) ValueConverter.convert(DatabaseType.MYSQL,
                col(Types.DATE, "DATE"), 20_000);
        assertEquals(java.sql.Date.valueOf(java.time.LocalDate.ofEpochDay(20_000)), fromDays);
        java.sql.Date fromMillis = (java.sql.Date) ValueConverter.convert(DatabaseType.MYSQL,
                col(Types.DATE, "DATE"), 1_797_292_800_000L);
        assertEquals("2026-12-15", fromMillis.toString());
        Time tm = (Time) ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIME, "TIME"), 3_661_000L);
        assertEquals("01:01:01", tm.toString());
        Time tmIso = (Time) ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIME, "TIME"), "T10:11:12");
        assertEquals("10:11:12", tmIso.toString());
        assertThrows(IllegalArgumentException.class,
                () -> ValueConverter.convert(DatabaseType.MYSQL, col(Types.DATE, "DATE"), "bad"));
    }

    @Test
    void convertsTimestampsForMysqlAndPostgres() {
        Object mysqlTs = ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIMESTAMP, "TIMESTAMP"), 1_797_292_800_000L);
        assertInstanceOf(Timestamp.class, mysqlTs);
        assertEquals(1_797_292_800_000L, ((Timestamp) mysqlTs).getTime());

        Object mysqlMicros = ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIMESTAMP, "DATETIME"), 1_797_292_800_000_000L);
        assertEquals(1_797_292_800_000L, ((Timestamp) mysqlMicros).getTime());

        Object mysqlNanos = ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIMESTAMP, "DATETIME"), 1_797_292_800_000_000_000L);
        assertEquals(1_797_292_800_000L, ((Timestamp) mysqlNanos).getTime());

        Object pgLocal = ValueConverter.convert(DatabaseType.POSTGRESQL, col(Types.TIMESTAMP, "timestamp"), 1_797_292_800_000L);
        assertInstanceOf(LocalDateTime.class, pgLocal);
        assertEquals(LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(1_797_292_800_000L), ZoneOffset.UTC), pgLocal);

        Object pgZoned = ValueConverter.convert(DatabaseType.POSTGRESQL, col(Types.TIMESTAMP, "timestamptz"), "2026-12-15T00:00:00Z");
        assertInstanceOf(OffsetDateTime.class, pgZoned);
        assertEquals(1_797_292_800_000L, ((OffsetDateTime) pgZoned).toInstant().toEpochMilli());

        Object pgOffset = ValueConverter.convert(DatabaseType.POSTGRESQL, col(Types.TIMESTAMP_WITH_TIMEZONE, "timestamptz"),
                "2026-12-15T08:00:00+08:00");
        assertEquals(1_797_292_800_000L, ((OffsetDateTime) pgOffset).toInstant().toEpochMilli());

        Object iso = ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIMESTAMP, "TIMESTAMP"), "2026-12-15T00:00:00Z");
        assertEquals(1_797_292_800_000L, ((Timestamp) iso).getTime());
        Object isoLocal = ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIMESTAMP, "TIMESTAMP"), "2026-12-15T00:00:00");
        assertEquals(1_797_292_800_000L, ((Timestamp) isoLocal).getTime());
        Object space = ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIMESTAMP, "TIMESTAMP"), "2026-12-15 00:00:00.000");
        assertEquals(1_797_292_800_000L, ((Timestamp) space).getTime());
        Object numericString = ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIMESTAMP, "TIMESTAMP"), "1797292800000");
        assertEquals(1_797_292_800_000L, ((Timestamp) numericString).getTime());
        Object dateOnly = ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIMESTAMP, "TIMESTAMP"), "2026-12-15");
        assertEquals(1_797_292_800_000L, ((Timestamp) dateOnly).getTime());
        Object bigInt = ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIMESTAMP, "TIMESTAMP"), BigInteger.valueOf(1_797_292_800_000L));
        assertEquals(1_797_292_800_000L, ((Timestamp) bigInt).getTime());
        assertThrows(IllegalArgumentException.class,
                () -> ValueConverter.convert(DatabaseType.MYSQL, col(Types.TIMESTAMP, "TIMESTAMP"), "not-a-date"));
    }

    @Test
    void jsonValuesConversion() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var node = mapper.readTree("{\"s\":\"x\",\"i\":5,\"b\":true,\"d\":1.25,\"n\":null,\"arr\":[1,2],\"o\":{\"a\":1}}");
        assertEquals("x", JsonValues.toJava(node.get("s")));
        assertEquals(5L, JsonValues.toJava(node.get("i")));
        assertEquals(true, JsonValues.toJava(node.get("b")));
        assertEquals(new BigDecimal("1.25"), JsonValues.toJava(node.get("d")));
        assertNull(JsonValues.toJava(node.get("n")));
        assertEquals("[1,2]", JsonValues.toJava(node.get("arr")));
        assertEquals("{\"a\":1}", JsonValues.toJava(node.get("o")));
        assertNull(JsonValues.toJava(null));
        assertEquals(java.util.Map.of("s", "x"), java.util.Map.of("s", JsonValues.toJava(node.get("s"))));
        var map = JsonValues.objectToMap(node);
        assertEquals("x", map.get("s"));
        assertEquals(5L, map.get("i"));
        assertEquals(0, JsonValues.objectToMap(node.get("s")).size());
        assertEquals(new BigDecimal("10"), JsonValues.toBigDecimal("10"));
        assertEquals(new BigDecimal("10"), JsonValues.toBigDecimal(BigInteger.TEN));
        assertEquals(new BigDecimal("1.5"), JsonValues.toBigDecimal(1.5d));
        assertEquals(new BigDecimal("3"), JsonValues.toBigDecimal(3));
        assertEquals(new BigDecimal("3"), JsonValues.toBigDecimal(BigDecimal.valueOf(3)));
        assertNull(JsonValues.toBigDecimal(null));
        assertEquals(new BigInteger("123456789012345678901234567890"), JsonValues.toJava(mapper.readTree("123456789012345678901234567890")));
    }

}
