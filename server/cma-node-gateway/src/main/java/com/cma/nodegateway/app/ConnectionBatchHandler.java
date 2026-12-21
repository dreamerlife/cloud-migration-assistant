package com.cma.nodegateway.app;

import com.cma.node.v1.Connection;
import com.cma.node.v1.ConnectionBatch;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import com.cma.nodegateway.domain.NodeTaskReportSink;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/** 节点上报的网络连接（ConnectionBatch）分发到采集任务落库端口（T2-07） */
@Component
public class ConnectionBatchHandler implements NodeReportHandler {

    private final NodeTaskReportSink sink;

    public ConnectionBatchHandler(NodeTaskReportSink sink) {
        this.sink = sink;
    }

    @Override
    public boolean supports(NodeMessage.BodyCase body) {
        return body == NodeMessage.BodyCase.CONNECTION_BATCH;
    }

    @Override
    public void handle(NodeRecord node, NodeMessage message) {
        if (!message.hasConnectionBatch()) {
            return;
        }
        ConnectionBatch batch = message.getConnectionBatch();
        List<NodeTaskReportSink.ConnectionReport> items = batch.getItemsList().stream()
                .map(ConnectionBatchHandler::connection)
                .toList();
        sink.connectionBatch(node, items);
    }

    private static NodeTaskReportSink.ConnectionReport connection(Connection item) {
        Instant firstSeen = item.getFirstSeen() > 0 ? Instant.ofEpochSecond(item.getFirstSeen()) : null;
        Instant lastSeen = item.getLastSeen() > 0 ? Instant.ofEpochSecond(item.getLastSeen()) : null;
        String protocol = item.getProtocol() == null || item.getProtocol().isBlank() ? "tcp" : item.getProtocol();
        return new NodeTaskReportSink.ConnectionReport(item.getSrcIp(), item.getDstIp(), item.getDstPort(),
                item.getProcess(), firstSeen, lastSeen, item.getCount(), protocol, item.getProcessArgsList());
    }
}
