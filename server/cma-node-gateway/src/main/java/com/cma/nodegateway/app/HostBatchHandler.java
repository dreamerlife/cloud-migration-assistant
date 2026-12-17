package com.cma.nodegateway.app;

import com.cma.node.v1.HostBatch;
import com.cma.node.v1.HostRecord;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import com.cma.nodegateway.domain.NodeTaskReportSink;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

/** 节点上报的主机采集结果（HostBatch）分发到采集任务落库端口（T2-07） */
@Component
public class HostBatchHandler implements NodeReportHandler {

    private final NodeTaskReportSink sink;

    public HostBatchHandler(NodeTaskReportSink sink) {
        this.sink = sink;
    }

    @Override
    public boolean supports(NodeMessage.BodyCase body) {
        return body == NodeMessage.BodyCase.HOST_BATCH;
    }

    @Override
    public void handle(NodeRecord node, NodeMessage message) {
        if (!message.hasHostBatch()) {
            return;
        }
        HostBatch batch = message.getHostBatch();
        List<NodeTaskReportSink.HostReport> hosts = batch.getHostsList().stream()
                .map(HostBatchHandler::host)
                .toList();
        sink.hostBatch(node, batch.getTaskId(), hosts);
    }

    private static NodeTaskReportSink.HostReport host(HostRecord record) {
        String payload = record.getPayloadJson().toString(StandardCharsets.UTF_8);
        Instant collectedAt = record.getCollectedAt() > 0 ? Instant.ofEpochSecond(record.getCollectedAt()) : null;
        return new NodeTaskReportSink.HostReport(record.getIp(), record.getHostname(), record.getSource(), payload,
                collectedAt);
    }
}
