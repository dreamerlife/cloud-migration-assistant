package com.cma.dbsync.core;

import com.cma.dbsync.spec.DatabaseType;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.Base64;

/**
 * Converts JSON values emitted by Debezium (with {@code decimal.handling.mode=string} and
 * {@code time.precision.mode=connect}) into JDBC-compatible values matching target column metadata.
 */
public final class ValueConverter {

    private static final DateTimeFormatter SPACE_TIMESTAMP = new DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd HH:mm:ss")
            .optionalStart()
            .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
            .optionalEnd()
            .toFormatter();

    private ValueConverter() {
    }

    public static Object convert(DatabaseType dialect, ColumnMetadata column, Object raw) {
        if (raw == null) {
            return null;
        }
        int type = column.jdbcType();
        return switch (type) {
            case Types.BOOLEAN, Types.BIT -> toBoolean(raw);
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER -> toInteger(raw);
            case Types.BIGINT -> toLong(raw);
            case Types.DECIMAL, Types.NUMERIC -> JsonValues.toBigDecimal(raw);
            case Types.FLOAT, Types.REAL, Types.DOUBLE -> toDouble(raw);
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR,
                    Types.CLOB, Types.NCLOB -> raw.toString();
            case Types.DATE -> toSqlDate(raw);
            case Types.TIME, Types.TIME_WITH_TIMEZONE -> toSqlTime(raw);
            case Types.TIMESTAMP -> toTimestampValue(dialect, column.typeName(), raw);
            case Types.TIMESTAMP_WITH_TIMEZONE -> toOffsetDateTime(raw);
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY, Types.BLOB -> toBytes(raw);
            default -> raw;
        };
    }

    private static Boolean toBoolean(Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof Number n) {
            return n.longValue() != 0L;
        }
        String s = raw.toString().trim().toLowerCase();
        return switch (s) {
            case "true", "1", "t", "yes" -> true;
            case "false", "0", "f", "no" -> false;
            default -> throw new IllegalArgumentException("cannot convert to boolean: " + raw);
        };
    }

    private static Integer toInteger(Object raw) {
        if (raw instanceof Number n) {
            return n.intValue();
        }
        if (raw instanceof Boolean b) {
            return b ? 1 : 0;
        }
        return Integer.parseInt(raw.toString().trim());
    }

    private static Long toLong(Object raw) {
        if (raw instanceof Number n) {
            return n.longValue();
        }
        if (raw instanceof Boolean b) {
            return b ? 1L : 0L;
        }
        return Long.parseLong(raw.toString().trim());
    }

    private static Double toDouble(Object raw) {
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        return Double.parseDouble(raw.toString().trim());
    }

    private static byte[] toBytes(Object raw) {
        if (raw instanceof byte[] bytes) {
            return bytes;
        }
        try {
            return Base64.getDecoder().decode(raw.toString().trim());
        } catch (IllegalArgumentException e) {
            return raw.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static java.sql.Date toSqlDate(Object raw) {
        if (raw instanceof Number n) {
            long v = n.longValue();
            LocalDate date = Math.abs(v) > 100_000L
                    ? LocalDate.ofInstant(Instant.ofEpochMilli(v), ZoneOffset.UTC)
                    : LocalDate.ofEpochDay(v);
            return java.sql.Date.valueOf(date);
        }
        String s = raw.toString().trim();
        if (s.length() >= 10) {
            return java.sql.Date.valueOf(LocalDate.parse(s.substring(0, 10)));
        }
        throw new IllegalArgumentException("cannot convert to date: " + raw);
    }

    private static Time toSqlTime(Object raw) {
        if (raw instanceof Number n) {
            long v = n.longValue();
            long millis = Math.abs(v) > 100_000_000L ? (v > 100_000_000_000_000L ? v / 1_000_000L : v / 1000L) : v;
            return new Time(Math.floorMod(millis, 86_400_000L));
        }
        String s = raw.toString().trim();
        if (s.contains("T")) {
            return Time.valueOf(LocalTime.parse(s.substring(s.indexOf('T') + 1)));
        }
        return Time.valueOf(LocalTime.parse(s));
    }

    private static Object toTimestampValue(DatabaseType dialect, String typeName, Object raw) {
        long millis = toEpochMillis(raw);
        if (dialect == DatabaseType.POSTGRESQL) {
            String tn = typeName == null ? "" : typeName.toLowerCase();
            if (tn.contains("with time zone") || tn.contains("timestamptz")) {
                return OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC);
            }
            return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC);
        }
        return new Timestamp(millis);
    }

    private static OffsetDateTime toOffsetDateTime(Object raw) {
        return OffsetDateTime.ofInstant(Instant.ofEpochMilli(toEpochMillis(raw)), ZoneOffset.UTC);
    }

    static long toEpochMillis(Object raw) {
        if (raw instanceof Number n) {
            return normalizeEpochNumber(n.longValue());
        }
        if (raw instanceof BigInteger bi) {
            return normalizeEpochNumber(bi.longValue());
        }
        if (raw instanceof BigDecimal bd) {
            return normalizeEpochNumber(bd.longValue());
        }
        String s = raw.toString().trim();
        if (s.matches("-?\\d+")) {
            return normalizeEpochNumber(Long.parseLong(s));
        }
        try {
            return Instant.parse(s).toEpochMilli();
        } catch (RuntimeException ignored) {
            // try next formats
        }
        try {
            return OffsetDateTime.parse(s).toInstant().toEpochMilli();
        } catch (RuntimeException ignored) {
            // try next formats
        }
        try {
            return LocalDateTime.parse(s).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (RuntimeException ignored) {
            // try next formats
        }
        try {
            return LocalDateTime.parse(s, SPACE_TIMESTAMP).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (RuntimeException ignored) {
            // try next formats
        }
        if (s.length() >= 10) {
            try {
                return LocalDate.parse(s.substring(0, 10)).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli();
            } catch (RuntimeException ignored) {
                // fall through to error
            }
        }
        throw new IllegalArgumentException("cannot convert to timestamp: " + raw);
    }

    private static long normalizeEpochNumber(long value) {
        long abs = Math.abs(value);
        if (abs >= 100_000_000_000_000_000L) {
            return value / 1_000_000L;
        }
        if (abs >= 100_000_000_000_000L) {
            return value / 1_000L;
        }
        return value;
    }
}
