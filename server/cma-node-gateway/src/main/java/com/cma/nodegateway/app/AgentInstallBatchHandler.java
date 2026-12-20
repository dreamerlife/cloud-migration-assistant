package com.cma.nodegateway.app;

import com.cma.node.v1.AgentInstallBatch;
import com.cma.node.v1.AgentInstallReport;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import com.cma.nodegateway.domain.NodeTaskReportSink;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Agent 安装结果上报处理器（T3-02）：把节点经 SSH/WinRM 安装 Agent 后的
 * 系统支持判定与能力探测结果转发给落库端口（cma-discovery 标记主机能力/回退并自动创建无代理回退任务）。
 */
@Component
public class AgentInstallBatchHandler implements NodeReportHandler {

    private final NodeTaskReportSink sink;

    public AgentInstallBatchHandler(NodeTaskReportSink sink) {
        this.sink = sink;
    }

    @Override
    public boolean supports(NodeMessage.BodyCase body) {
        return body == NodeMessage.BodyCase.AGENT_INSTALL_BATCH;
    }

    @Override
    public void handle(NodeRecord node, NodeMessage message) {
        if (!message.hasAgentInstallBatch()) {
            return;
        }
        AgentInstallBatch batch = message.getAgentInstallBatch();
        List<NodeTaskReportSink.AgentInstallReport> items = batch.getItemsList().stream()
                .map(AgentInstallBatchHandler::report)
                .toList();
        sink.agentInstallBatch(node, items);
    }

    private static NodeTaskReportSink.AgentInstallReport report(AgentInstallReport item) {
        return new NodeTaskReportSink.AgentInstallReport(item.getTaskId(), item.getTarget(), item.getAction(),
                item.getReason(), item.getOsName(), item.getOsVersion(), item.getArch(), item.getMode(),
                item.getFallback(), item.getFallbackReason(), item.getAgentVersion());
    }
}
