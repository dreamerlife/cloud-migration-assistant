package com.cma.perf.domain;

import com.cma.common.Ids;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;

/**
 * 性能指标断点检测器（纯领域规则，T3-14，P-03）。
 * 中断 ≤ 1 小时视为可自动补采窗口（不标缺失）；连续无数据严格 > 1 小时记为缺失区间。
 * 内部通过 TreeSet 排序去重，天然支持乱序与重复时间戳到达。
 */
public final class MetricGapDetector {

    /** 默认可自动补采最大中断时长（1 小时） */
    public static final Duration DEFAULT_MAX_RECOVERABLE_GAP = Duration.ofHours(1);

    private MetricGapDetector() {}

    public static List<MetricGap> detect(UUID tenantId, UUID projectId, UUID hostId,
                                         Collection<Instant> timestamps, Instant windowEnd,
                                         Duration maxRecoverableGap) {
        if (timestamps == null || timestamps.isEmpty()) {
            return List.of();
        }
        Duration threshold = maxRecoverableGap == null ? DEFAULT_MAX_RECOVERABLE_GAP : maxRecoverableGap;
        TreeSet<Instant> sorted = new TreeSet<>(timestamps);
        List<MetricGap> gaps = new ArrayList<>();

        Instant prev = null;
        for (Instant curr : sorted) {
            if (prev != null && Duration.between(prev, curr).compareTo(threshold) > 0) {
                gaps.add(new MetricGap(Ids.uuidv7(), tenantId, projectId, hostId, prev, curr));
            }
            prev = curr;
        }
        if (prev != null && windowEnd != null && Duration.between(prev, windowEnd).compareTo(threshold) > 0) {
            gaps.add(new MetricGap(Ids.uuidv7(), tenantId, projectId, hostId, prev, windowEnd));
        }
        return gaps;
    }
}
