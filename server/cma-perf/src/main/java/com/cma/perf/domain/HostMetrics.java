package com.cma.perf.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 主机性能查询结果（T3-16）：时间序列、窗口统计值与缺失时段 */
public record HostMetrics(
        UUID hostId,
        int days,
        Instant from,
        Instant to,
        List<MetricSeries> series,
        List<MetricStat> stats,
        List<MetricGap> gaps) {

    public HostMetrics {
        series = series == null ? List.of() : List.copyOf(series);
        stats = stats == null ? List.of() : List.copyOf(stats);
        gaps = gaps == null ? List.of() : List.copyOf(gaps);
    }
}
