package com.cma.nodegateway.domain;

import java.time.Instant;
import java.util.List;

/**
 * 节点上报的采集任务结果落库端口（T2-07）。实现由 cma-discovery 提供，在 cma-app 装配；
 * 节点网关只负责协议解析与按 (node_id, seq) 幂等分发，不直接操作采集任务/主机表。
 */
public interface NodeTaskReportSink {

    void taskEvent(NodeRecord node, TaskEventReport event);

    void hostBatch(NodeRecord node, String taskId, List<HostReport> hosts);

    void connectionBatch(NodeRecord node, List<ConnectionReport> connections);

    /** Agent 安装结果（AgentInstallBatch，T3-02） */
    void agentInstallBatch(NodeRecord node, List<AgentInstallReport> reports);

    /** 逐主机采样状态上报（SamplingReport，A-04） */
    void samplingReport(NodeRecord node, SamplingReportReport report);

    /** Agent 控制指令执行结果（AgentControlResult，B-04）：由 Agent 经采集节点回传控制台落库 */
    void agentControlResult(NodeRecord node, AgentControlResultReport report);

    /** 任务状态与进度（TaskEvent） */
    record TaskEventReport(String taskId, String status, int percent, List<HostFailureReport> failures) {

        public TaskEventReport {
            failures = failures == null ? List.of() : List.copyOf(failures);
        }
    }

    /** 失败主机（HostFailure） */
    record HostFailureReport(String target, String reason, String detail) {}

    /** 主机采集结果（HostRecord）；payloadJson 为 UTF-8 的 JSON 文本 */
    record HostReport(String ip, String hostname, String source, String payloadJson, Instant collectedAt) {}

    /** 网络连接（Connection） */
    record ConnectionReport(String srcIp, String dstIp, int dstPort, String process, Instant firstSeen,
                            Instant lastSeen, long count, String protocol, List<String> processArgs) {

        public ConnectionReport {
            processArgs = processArgs == null ? List.of() : List.copyOf(processArgs);
        }
    }

    /** Agent 安装结果（AgentInstallReport，T3-02） */
    record AgentInstallReport(String taskId, String target, String action, String reason,
                              String osName, String osVersion, String arch,
                              String mode, boolean fallback, String fallbackReason, String agentVersion) {}

    /** 逐主机采样状态（SamplingReport，A-04） */
    record SamplingReportReport(String samplingId, long revision, String status, Instant lastSampledAt,
                                int failureCount, String failureReason) {}

    /** Agent 控制指令执行结果（AgentControlResult，B-04） */
    record AgentControlResultReport(String controlId, String instanceId, String action, boolean ok,
                                    String error, Instant executedAt, String hostIp) {}
}
