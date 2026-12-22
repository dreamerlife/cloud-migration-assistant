package com.cma.config;

import com.cma.nodegateway.domain.NodeMetricSink;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.perf.app.MetricIngestService;
import com.cma.perf.domain.MetricSample;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/** 节点指标上报端口装配（T3-12）：桥接 cma-node-gateway 与 cma-perf 的指标入库服务 */
@Configuration
public class NodeMetricSinkConfig {

    @Bean
    public NodeMetricSink nodeMetricSink(MetricIngestService ingestService) {
        return (NodeRecord node, List<NodeMetricSink.MetricPointReport> points) -> {
            List<MetricSample> samples = points.stream()
                    .map(p -> new MetricSample(p.hostIp(), p.metric(), p.ts(), p.avg(), p.max(),
                            p.samplingId(), p.source()))
                    .toList();
            return ingestService.ingest(node.tenantId(), node.projectId(), node.id(), samples).written();
        };
    }
}
