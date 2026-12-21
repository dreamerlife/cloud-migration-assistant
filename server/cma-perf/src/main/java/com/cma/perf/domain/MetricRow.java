package com.cma.perf.domain;

import java.time.Instant;
import java.util.UUID;

/** metric_1m 表持久化行（显式携带 tenantId，因 metric_1m 未启用 RLS） */
public record MetricRow(UUID tenantId, UUID hostId, String metric, Instant ts, double avg, double max) {}
