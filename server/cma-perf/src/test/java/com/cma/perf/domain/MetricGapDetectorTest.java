package com.cma.perf.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricGapDetectorTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();

    @Test
    void noGapFor50MinOrExact60MinInterruptionAndOutOfOrder() {
        Instant t0 = Instant.parse("2026-12-20T10:00:00Z");
        // 乱序 + 50 分钟断网恢复 -> 无缺失
        List<MetricGap> gaps50 = MetricGapDetector.detect(TENANT, PROJECT, HOST,
                List.of(t0.plus(Duration.ofMinutes(50)), t0), t0.plus(Duration.ofMinutes(55)),
                Duration.ofHours(1));
        assertTrue(gaps50.isEmpty());

        // 恰好 60 分钟边界 -> 无缺失
        List<MetricGap> gaps60 = MetricGapDetector.detect(TENANT, PROJECT, HOST,
                List.of(t0, t0.plus(Duration.ofMinutes(60))), t0.plus(Duration.ofMinutes(65)),
                Duration.ofHours(1));
        assertTrue(gaps60.isEmpty());
    }

    @Test
    void detectsExactGapFor2HourInterruptionAndTrailingGap() {
        Instant t0 = Instant.parse("2026-12-20T10:00:00Z");
        Instant t2h = t0.plus(Duration.ofHours(2));
        Instant end = t2h.plus(Duration.ofMinutes(125));

        List<MetricGap> gaps = MetricGapDetector.detect(TENANT, PROJECT, HOST,
                List.of(t2h, t0, t0), end, Duration.ofHours(1));
        assertEquals(2, gaps.size());
        assertEquals(t0, gaps.get(0).startTs());
        assertEquals(t2h, gaps.get(0).endTs());
        assertEquals(t2h, gaps.get(1).startTs());
        assertEquals(end, gaps.get(1).endTs());
    }

    @Test
    void emptyTimestampsReturnsNoGaps() {
        assertTrue(MetricGapDetector.detect(TENANT, PROJECT, HOST, List.of(), Instant.now(), Duration.ofHours(1)).isEmpty());
    }
}
