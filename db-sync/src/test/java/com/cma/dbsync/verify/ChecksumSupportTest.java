package com.cma.dbsync.verify;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChecksumSupportTest {

    @Test
    void canonicalFormatsAreTypeAware() {
        StringBuilder sb = new StringBuilder();
        ChecksumSupport.appendValue(sb, null);
        ChecksumSupport.appendValue(sb, true);
        ChecksumSupport.appendValue(sb, 5L);
        ChecksumSupport.appendValue(sb, 1.5d);
        ChecksumSupport.appendValue(sb, new BigDecimal("12.30"));
        ChecksumSupport.appendValue(sb, new Timestamp(1000L));
        ChecksumSupport.appendValue(sb, java.sql.Date.valueOf("2026-12-15"));
        ChecksumSupport.appendValue(sb, new byte[] {1, 2});
        ChecksumSupport.appendValue(sb, "text");
        String s = sb.toString();
        assertTrue(s.contains("N\u001F"));
        assertTrue(s.contains("B1\u001F"));
        assertTrue(s.contains("I5\u001F"));
        assertTrue(s.contains("F1.5\u001F"));
        assertTrue(s.contains("D12.30\u001F"));
        assertTrue(s.contains("T1000\u001F"));
        assertTrue(s.contains("A2026-12-15\u001F"));
        assertTrue(s.contains("XAQI=\u001F"));
        assertTrue(s.contains("Stext\u001F"));
    }

    @Test
    void bucketsAreDeterministicAndUseConfiguredPkIndexes() {
        Object[] row = new Object[] {42L, "x", 7};
        String pk1 = ChecksumSupport.canonicalPk(row, new int[] {0});
        String pk2 = ChecksumSupport.canonicalPk(new Object[] {"x", 42L}, new int[] {1});
        assertEquals(pk1, pk2);
        int b = ChecksumSupport.bucketOf(pk1, 64);
        assertEquals(b, ChecksumSupport.bucketOf(pk1, 64));
        assertTrue(b >= 0 && b < 64);
        assertEquals(0, ChecksumSupport.bucketOf("anything", 1));
        String rowCanonical = ChecksumSupport.canonicalRow(row);
        assertEquals("I42\u001FSx\u001FI7\u001F", rowCanonical);
        byte[] bytes = "abc".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        long fnv = ChecksumSupport.fnv1a64(bytes);
        long crc = ChecksumSupport.crc32c(bytes);
        assertNotEquals(0, fnv);
        assertNotEquals(0, crc);
        assertEquals(fnv, ChecksumSupport.fnv1a64(bytes));
    }

    @Test
    void accumulatorsCompareMatchedAndMismatchedRows() {
        ChecksumSupport.Accumulator src = new ChecksumSupport.Accumulator(8);
        ChecksumSupport.Accumulator tgt = new ChecksumSupport.Accumulator(8);
        for (long id = 1; id <= 20; id++) {
            Object[] row = new Object[] {id, "note-" + id, new BigDecimal("1.50")};
            src.addRow(row, new int[] {0});
            tgt.addRow(row.clone(), new int[] {0});
        }
        ChecksumSupport.CompareResult ok = ChecksumSupport.compare(src, tgt, 8);
        assertTrue(ok.matched());
        assertEquals(20, ok.sourceRows());
        assertEquals(20, ok.targetRows());
        assertEquals(0, ok.mismatchedBuckets());
        assertTrue(ok.diffs().isEmpty());

        Object[] changed = new Object[] {5L, "changed", new BigDecimal("1.50")};
        tgt = new ChecksumSupport.Accumulator(8);
        for (long id = 1; id <= 20; id++) {
            Object[] row = id == 5 ? changed : new Object[] {id, "note-" + id, new BigDecimal("1.50")};
            tgt.addRow(row, new int[] {0});
        }
        ChecksumSupport.CompareResult bad = ChecksumSupport.compare(src, tgt, 8);
        assertFalse(bad.matched());
        assertEquals(1, bad.mismatchedBuckets());
        assertEquals(20, bad.targetRows());
        assertEquals(8, bad.buckets());
        assertEquals(1, bad.diffs().size());
        ChecksumSupport.BucketDiff diff = bad.diffs().get(0);
        assertNotEquals(diff.sourceHash(), diff.targetHash());

        ChecksumSupport.Accumulator missing = new ChecksumSupport.Accumulator(8);
        missing.addRow(new Object[] {1L, "note-1", new BigDecimal("1.50")}, new int[] {0});
        ChecksumSupport.CompareResult countBad = ChecksumSupport.compare(src, missing, 8);
        assertFalse(countBad.matched());
        assertEquals(20, countBad.sourceRows());
        assertEquals(1, countBad.targetRows());
        assertThrows(IllegalArgumentException.class, () -> new ChecksumSupport.Accumulator(0));
    }
}
