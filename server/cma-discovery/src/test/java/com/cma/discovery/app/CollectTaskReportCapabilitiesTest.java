package com.cma.discovery.app;

import com.cma.discovery.domain.AgentHostSupportRepository;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.HostReport;
import com.cma.discovery.domain.HostReportRepository;
import com.cma.discovery.domain.HostSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CollectTaskReportCapabilitiesTest {

    @Test
    void recordsAgentFallbackCapabilitiesAndIncompleteDependencyFlag() {
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID nodeId = UUID.randomUUID();
        UUID hostId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-20T03:00:00Z");

        CollectTaskRepository tasks = mock(CollectTaskRepository.class);
        HostReportRepository hosts = mock(HostReportRepository.class);
        MiddlewareDetectionService detection = mock(MiddlewareDetectionService.class);
        ActiveProjectGuard guard = mock(ActiveProjectGuard.class);
        CredentialService creds = mock(CredentialService.class);
        AgentHostSupportRepository agentSupport = mock(AgentHostSupportRepository.class);

        CollectTaskReportService service = new CollectTaskReportService(
                tasks, hosts, detection, guard, creds, mock(CredentialReleaseExecutor.class), new ObjectMapper(),
                Clock.fixed(now, ZoneOffset.UTC));
        service.setAgentHostSupport(agentSupport);

        when(hosts.saveHost(eq(tenantId), eq(projectId), eq("10.0.1.9"), eq("host-a"),
                eq(HostSource.AGENT), any(), any())).thenReturn(hostId);

        String payload = "{\"agent_capabilities\":{\"mode\":\"poll\",\"fallback\":true,\"fallback_reason\":\"kernel < 4.18\"}}";
        service.applyHostBatch(tenantId, projectId, nodeId, "t-1",
                List.of(new HostReport("10.0.1.9", "host-a", "agent", payload, now)));

        verify(agentSupport).recordCapabilities(
                tenantId, projectId, hostId, "poll", true, "kernel < 4.18");
        verify(agentSupport).recordAgentReport(tenantId, projectId, hostId, nodeId, "10.0.1.9", now, now);
    }
}
