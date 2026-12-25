package com.cma.perf.domain;

import java.time.Instant;

/** 外部上报的 1 分钟粒度指标样本（按 hostIp 解析主机；无代理采样点携带 samplingId/source）。 */
public record MetricSample(String hostIp, String metric, Instant ts, double avg, double max,
                           String samplingId, String source) {

    public MetricSample(String hostIp, String metric, Instant ts, double avg, double max) {
        this(hostIp, metric, ts, avg, max, "", "");
    }

    public MetricSample {
        samplingId = samplingId == null ? "" : samplingId;
        source = source == null ? "" : source;
    }
}
