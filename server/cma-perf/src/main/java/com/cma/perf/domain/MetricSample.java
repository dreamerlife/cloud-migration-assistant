package com.cma.perf.domain;

import java.time.Instant;

/** 外部上报的 1 分钟粒度指标样本（按 hostIp 解析主机） */
public record MetricSample(String hostIp, String metric, Instant ts, double avg, double max) {}
