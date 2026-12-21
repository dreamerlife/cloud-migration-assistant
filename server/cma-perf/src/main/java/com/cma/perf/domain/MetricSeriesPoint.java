package com.cma.perf.domain;

import java.time.Instant;

/** 1 分钟粒度性能指标点（来自 metric_1m，T3-16 性能曲线） */
public record MetricSeriesPoint(Instant ts, double avg, double max) {}
