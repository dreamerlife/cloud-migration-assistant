package com.cma.config;

import com.cma.discovery.app.SamplingService;
import com.cma.discovery.domain.AgentHostSupportRepository;
import com.cma.discovery.domain.PerfSampling;
import com.cma.discovery.domain.PerfSamplingRepository;
import com.cma.perf.domain.AgentMetricObserver;
import com.cma.perf.domain.SamplingPointAuthorizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Optional;
import java.util.UUID;

/** 采样指标授权与 Agent 接管桥接装配（A-04）：cma-perf 端口由 cma-discovery 的采样服务实现。 */
@Configuration
public class SamplingIntegrationConfig {

    @Bean
    public SamplingPointAuthorizer samplingPointAuthorizer(PerfSamplingRepository sampling) {
        return (tenantId, projectId, nodeId, samplingId, ts) -> {
            UUID id;
            try {
                id = UUID.fromString(samplingId == null ? "" : samplingId.trim());
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
            Optional<PerfSampling> found = sampling.find(tenantId, projectId, id);
            if (found.isEmpty() || !found.get().nodeId().equals(nodeId)) {
                return Optional.empty();
            }
            PerfSampling job = found.get();
            if (ts == null || ts.isBefore(job.lifecycle().startedAt()) || !ts.isBefore(job.lifecycle().expiresAt())
                    || !ts.isBefore(job.lifecycle().authorizedUntil())) {
                return Optional.empty();
            }
            return Optional.of(job.hostId());
        };
    }

    @Bean
    public AgentMetricObserver agentMetricObserver(SamplingService sampling, AgentHostSupportRepository hosts) {
        return (tenantId, projectId, hostId, nodeId, hostIp, ts) -> {
            hosts.recordAgentMetric(tenantId, projectId, hostId, nodeId, hostIp, ts);
            sampling.onAgentMetric(tenantId, projectId, hostId, ts);
        };
    }

    @Bean
    public com.cma.project.domain.ProjectSamplingStopper projectSamplingStopper(SamplingService sampling) {
        return sampling::stopForArchivedProject;
    }
}
