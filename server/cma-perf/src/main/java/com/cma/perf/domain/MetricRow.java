package com.cma.perf.domain;

import java.time.Instant;
import java.util.UUID;

/** metric_1m 表持久化行（显式携带 tenantId，因 metric_1m 未启用 RLS；source 为空表示旧数据/来源未知） */
public record MetricRow(UUID tenantId, UUID hostId, String metric, Instant ts, double avg, double max,
                        String source) {

    public MetricRow(UUID tenantId, UUID hostId, String metric, Instant ts, double avg, double max) {
        this(tenantId, hostId, metric, ts, avg, max, "");
    }

    public MetricRow {
        source = source == null ? "" : source;
    }
}
