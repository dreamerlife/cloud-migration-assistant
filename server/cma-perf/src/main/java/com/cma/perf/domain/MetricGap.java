package com.cma.perf.domain;

import java.time.Instant;
import java.util.UUID;

/** 指标缺失时段记录（连续无数据 > 1 小时，对应 metric_gap 表） */
public record MetricGap(
        UUID id,
        UUID tenantId,
        UUID projectId,
        UUID hostId,
        Instant startTs,
        Instant endTs) {}
