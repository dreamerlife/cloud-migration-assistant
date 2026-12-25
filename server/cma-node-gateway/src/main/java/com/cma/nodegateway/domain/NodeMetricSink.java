package com.cma.nodegateway.domain;

import java.time.Instant;
import java.util.List;

/**
 * 节点上报的性能指标批次落库端口（T3-12）。实现由 cma-perf 提供，在 cma-app 装配；
 * 节点网关只负责协议解析与按 (node_id, seq) 幂等分发，不直接操作指标表。
 */
public interface NodeMetricSink {

    /** 消费节点上报的 1 分钟粒度指标点，返回成功写入点数 */
    int metricBatch(NodeRecord node, List<MetricPointReport> points);

    /** 节点上报的单条指标点（MetricPoint） */
    record MetricPointReport(String hostIp, String metric, Instant ts, double avg, double max,
                             String samplingId, String source) {

        public MetricPointReport(String hostIp, String metric, Instant ts, double avg, double max) {
            this(hostIp, metric, ts, avg, max, "", "");
        }
    }
}
