package com.cma.perf.domain;

import java.util.UUID;

/** 主机单指标统计值（对齐 metric_stat 表，主键为 (host_id, metric)） */
public record MetricStat(
        UUID tenantId,
        UUID hostId,
        String metric,
        int windowDays,
        double avg,
        double p95,
        double peak) {}
