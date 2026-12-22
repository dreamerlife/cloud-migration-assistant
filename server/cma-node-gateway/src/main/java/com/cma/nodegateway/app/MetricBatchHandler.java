package com.cma.nodegateway.app;

import com.cma.node.v1.MetricBatch;
import com.cma.node.v1.MetricPoint;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeMetricSink;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 节点上报的指标批次（MetricBatch）处理器（T3-12）：
 * 按 (node_id, seq) 幂等（由 NodeRegistryService 事务保障），转发至 NodeMetricSink。
 * 若业务层因归档项目等抛出异常，账本与序号推进一并回滚。
 */
@Component
public class MetricBatchHandler implements NodeReportHandler {

    private final NodeMetricSink sink;

    public MetricBatchHandler(NodeMetricSink sink) {
        this.sink = sink;
    }

    @Override
    public boolean supports(NodeMessage.BodyCase body) {
        return body == NodeMessage.BodyCase.METRIC_BATCH;
    }

    @Override
    public void handle(NodeRecord node, NodeMessage message) {
        if (!message.hasMetricBatch()) {
            return;
        }
        MetricBatch batch = message.getMetricBatch();
        List<MetricPoint> raw = batch.getPointsList();
        if (raw.isEmpty()) {
            return;
        }
        List<NodeMetricSink.MetricPointReport> items = new ArrayList<>(raw.size());
        for (MetricPoint point : raw) {
            Instant ts = point.getTs() > 0 ? Instant.ofEpochSecond(point.getTs()) : null;
            items.add(new NodeMetricSink.MetricPointReport(
                    point.getHostIp(), point.getMetric(), ts, point.getAvg(), point.getMax(),
                    point.getSamplingId(), point.getSource()));
        }
        sink.metricBatch(node, items);
    }
}
