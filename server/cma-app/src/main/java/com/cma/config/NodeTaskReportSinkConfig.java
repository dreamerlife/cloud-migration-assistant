package com.cma.config;

import com.cma.discovery.app.AgentInstallService;
import com.cma.discovery.app.CollectTaskReportService;
import com.cma.discovery.app.SamplingService;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeTaskReportSink;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/** 采集任务上报落库端口装配（T2-07）：把节点网关的上报分发桥接到 cma-discovery 的落库服务。 */
@Configuration
public class NodeTaskReportSinkConfig {

    @Bean
    public NodeTaskReportSink nodeTaskReportSink(CollectTaskReportService reports,
                                                 AgentInstallService agentInstallService,
                                                 SamplingService samplingService) {
        return new NodeTaskReportSink() {
            @Override
            public void taskEvent(NodeRecord node, TaskEventReport event) {
                List<CollectTaskFailure> failures = event.failures().stream()
                        .map(failure -> new CollectTaskFailure(failure.target(), failure.reason(), failure.detail()))
                        .toList();
                reports.applyTaskEvent(node.tenantId(), node.projectId(), node.id(),
                        new com.cma.discovery.domain.TaskEventReport(event.taskId(), event.status(), event.percent(),
                                failures));
            }

            @Override
            public void hostBatch(NodeRecord node, String taskId, List<HostReport> hosts) {
                List<com.cma.discovery.domain.HostReport> items = hosts.stream()
                        .map(host -> new com.cma.discovery.domain.HostReport(host.ip(), host.hostname(),
                                host.source(), host.payloadJson(), host.collectedAt()))
                        .toList();
                reports.applyHostBatch(node.tenantId(), node.projectId(), node.id(), taskId, items);
            }

            @Override
            public void connectionBatch(NodeRecord node, List<ConnectionReport> connections) {
                List<com.cma.discovery.domain.ConnectionReport> items = connections.stream()
                        .map(item -> new com.cma.discovery.domain.ConnectionReport(item.srcIp(), item.dstIp(),
                                item.dstPort(), item.process(), item.firstSeen(), item.lastSeen(), item.count(),
                                item.protocol(), item.processArgs()))
                        .toList();
                reports.applyConnectionBatch(node.tenantId(), node.projectId(), node.id(), items);
            }

            @Override
            public void agentInstallBatch(NodeRecord node, List<AgentInstallReport> reports) {
                List<AgentInstallService.InstallReport> items = reports.stream()
                        .map(item -> new AgentInstallService.InstallReport(item.taskId(), item.target(),
                                item.action(), item.reason(), item.osName(), item.osVersion(), item.arch(),
                                item.mode(), item.fallback(), item.fallbackReason(), item.agentVersion()))
                        .toList();
                agentInstallService.applyInstallReports(node.tenantId(), node.projectId(), node.id(), items);
            }

            @Override
            public void samplingReport(NodeRecord node, SamplingReportReport report) {
                samplingService.applyReport(node.tenantId(), node.projectId(), node.id(),
                        new SamplingService.Report(report.samplingId(), report.revision(), report.status(),
                                report.lastSampledAt(), report.failureCount(), report.failureReason()));
            }

            @Override
            public void agentControlResult(NodeRecord node, AgentControlResultReport report) {
                agentInstallService.applyControlResult(node.tenantId(), node.projectId(), node.id(),
                        report.controlId(), report.hostIp(), report.ok(), report.error());
            }
        };
    }
}
