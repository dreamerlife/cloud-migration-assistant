package com.cma.perf.domain;

/** 指标批量入库结果统计 */
public record MetricIngestResult(int received, int written, int skippedUnknownHost, int skippedInvalid) {}
