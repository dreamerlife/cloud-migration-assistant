package com.cma.dbsync.verify;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.zip.CRC32C;

/** Deterministic canonicization and bucket hashing used by the source/target verifier. */
public final class ChecksumSupport {

    private static final char FIELD_SEP = '\u001F';

    private ChecksumSupport() {
    }

    public static void appendValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append('N');
        } else if (value instanceof Boolean b) {
            sb.append('B').append(b ? '1' : '0');
        } else if (value instanceof Timestamp ts) {
            sb.append('T').append(ts.getTime());
        } else if (value instanceof java.sql.Date d) {
            sb.append('A').append(d);
        } else if (value instanceof BigDecimal bd) {
            sb.append('D').append(bd.toPlainString());
        } else if (value instanceof Double || value instanceof Float) {
            sb.append('F').append(value);
        } else if (value instanceof Number n) {
            sb.append('I').append(n.longValue());
        } else if (value instanceof byte[] bytes) {
            sb.append('X').append(Base64.getEncoder().encodeToString(bytes));
        } else if (value instanceof java.sql.Array arr) {
            try {
                sb.append('R').append(Arrays.deepToString((Object[]) arr.getArray()));
            } catch (Exception e) {
                sb.append('R').append(arr);
            }
        } else {
            sb.append('S').append(value);
        }
        sb.append(FIELD_SEP);
    }

    public static String canonicalRow(Object[] values) {
        StringBuilder sb = new StringBuilder(128);
        for (Object v : values) {
            appendValue(sb, v);
        }
        return sb.toString();
    }

    public static String canonicalPk(Object[] values, int[] pkIndexes) {
        StringBuilder sb = new StringBuilder(32);
        for (int idx : pkIndexes) {
            appendValue(sb, values[idx]);
        }
        return sb.toString();
    }

    public static int bucketOf(String canonicalPk, int buckets) {
        CRC32C crc = new CRC32C();
        crc.update(canonicalPk.getBytes(StandardCharsets.UTF_8));
        return Math.floorMod((int) crc.getValue(), buckets);
    }

    public static long fnv1a64(byte[] bytes) {
        long hash = 0xcbf29ce484222325L;
        for (byte b : bytes) {
            hash ^= (b & 0xffL);
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    public static long crc32c(byte[] bytes) {
        CRC32C crc = new CRC32C();
        crc.update(bytes);
        return crc.getValue();
    }

    public static final class Accumulator {
        private final int buckets;
        private final long[] counts;
        private final long[] fnvXor;
        private final long[] crcXor;
        private long totalRows;

        public Accumulator(int buckets) {
            if (buckets < 1) {
                throw new IllegalArgumentException("buckets must be >= 1");
            }
            this.buckets = buckets;
            this.counts = new long[buckets];
            this.fnvXor = new long[buckets];
            this.crcXor = new long[buckets];
        }

        public void addRow(Object[] values, int[] pkIndexes) {
            String pk = canonicalPk(values, pkIndexes);
            int bucket = bucketOf(pk, buckets);
            String canonical = canonicalRow(values);
            byte[] bytes = canonical.getBytes(StandardCharsets.UTF_8);
            counts[bucket]++;
            fnvXor[bucket] ^= fnv1a64(bytes);
            crcXor[bucket] ^= crc32c(bytes);
            totalRows++;
        }

        public long totalRows() {
            return totalRows;
        }

        public long count(int bucket) {
            return counts[bucket];
        }

        public long fnvXor(int bucket) {
            return fnvXor[bucket];
        }

        public long crcXor(int bucket) {
            return crcXor[bucket];
        }

        public String hashHex(int bucket) {
            return String.format("%016x:%08x", fnvXor[bucket], crcXor[bucket] & 0xffffffffL);
        }
    }

    public record BucketDiff(int bucket, long sourceCount, long targetCount, String sourceHash, String targetHash) {
    }

    public record CompareResult(boolean matched, long sourceRows, long targetRows, int mismatchedBuckets,
                                List<BucketDiff> diffs, int buckets) {
    }

    public static CompareResult compare(Accumulator source, Accumulator target, int buckets) {
        java.util.ArrayList<BucketDiff> diffs = new java.util.ArrayList<>();
        for (int b = 0; b < buckets; b++) {
            boolean equal = source.count(b) == target.count(b)
                    && source.fnvXor(b) == target.fnvXor(b)
                    && source.crcXor(b) == target.crcXor(b);
            if (!equal) {
                diffs.add(new BucketDiff(b, source.count(b), target.count(b), source.hashHex(b), target.hashHex(b)));
            }
        }
        boolean matched = source.totalRows() == target.totalRows() && diffs.isEmpty();
        return new CompareResult(matched, source.totalRows(), target.totalRows(), diffs.size(), List.copyOf(diffs), buckets);
    }
}
