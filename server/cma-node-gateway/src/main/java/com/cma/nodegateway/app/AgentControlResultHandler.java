package com.cma.nodegateway.app;

import com.cma.node.v1.AgentControlResult;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import com.cma.nodegateway.domain.NodeTaskReportSink;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Agent 控制指令执行结果处理器（B-04）：把 Agent 经采集节点上报的 stop/uninstall 执行结果
 * 转发到落库端口（cma-discovery 更新指令状态为 completed/failed），按 (node_id, seq) 幂等。
 */
@Component
public class AgentControlResultHandler implements NodeReportHandler {

    private final NodeTaskReportSink sink;

    public AgentControlResultHandler(NodeTaskReportSink sink) {
        this.sink = sink;
    }

    @Override
    public boolean supports(NodeMessage.BodyCase body) {
        return body == NodeMessage.BodyCase.AGENT_CONTROL_RESULT;
    }

    @Override
    public void handle(NodeRecord node, NodeMessage message) {
        if (!message.hasAgentControlResult()) {
            return;
        }
        AgentControlResult result = message.getAgentControlResult();
        Instant executedAt = result.getExecutedAt() > 0 ? Instant.ofEpochSecond(result.getExecutedAt()) : null;
        sink.agentControlResult(node, new NodeTaskReportSink.AgentControlResultReport(
                result.getControlId(), result.getInstanceId(), result.getAction(), result.getOk(),
                result.getError(), executedAt, result.getHostIp()));
    }
}
