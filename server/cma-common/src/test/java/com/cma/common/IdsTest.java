package com.cma.common;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdsTest {

    @Test
    void versionAndVariant() {
        UUID id = Ids.uuidv7();
        assertEquals(7, id.version());
        assertEquals(2, id.variant());
    }

    @Test
    void timestampWithinCallWindow() {
        long before = System.currentTimeMillis();
        long ts = Ids.timestampMillis(Ids.uuidv7());
        long after = System.currentTimeMillis();
        assertTrue(ts >= before && ts <= after + 1, "timestamp " + ts + " not in [" + before + ", " + after + "]");
    }

    @Test
    void monotonicAndUniqueAsTextAndBytes() {
        int n = 200_000;
        Set<UUID> seen = new HashSet<>(n * 2);
        UUID prev = Ids.uuidv7();
        seen.add(prev);
        for (int i = 1; i < n; i++) {
            UUID cur = Ids.uuidv7();
            assertTrue(seen.add(cur), "duplicate " + cur);
            // PostgreSQL 按字节无符号比较 uuid，等价于十六进制文本比较
            assertTrue(prev.toString().compareTo(cur.toString()) < 0, prev + " !< " + cur);
            prev = cur;
        }
    }

    @Test
    void sequenceOverflowMovesToNextMillisecond() {
        // 用过去的时间戳，避免把 Ids 的进程级 lastMillis 推到未来而影响其它用例（用例执行顺序无关）
        long fixed = 1_700_000_000_000L;
        UUID last = Ids.next(fixed);
        for (int i = 0; i < 5000; i++) {
            UUID cur = Ids.next(fixed);
            assertTrue(last.toString().compareTo(cur.toString()) < 0);
            last = cur;
        }
        assertTrue(Ids.timestampMillis(last) > fixed, "should borrow future milliseconds after 4096 ids");
    }

    @Test
    void clockGoingBackwardsKeepsOrder() {
        UUID a = Ids.next(1_700_000_001_000L);
        UUID b = Ids.next(1_700_000_000_000L);
        assertTrue(a.toString().compareTo(b.toString()) < 0);
    }

    @Test
    void rejectsOtherVersions() {
        assertThrows(IllegalArgumentException.class, () -> Ids.timestampMillis(UUID.randomUUID()));
    }
}
