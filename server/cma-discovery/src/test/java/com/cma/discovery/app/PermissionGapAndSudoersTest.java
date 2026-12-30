package com.cma.discovery.app;

import com.cma.discovery.domain.AgentHostSupportRepository;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.HostReport;
import com.cma.discovery.domain.HostReportRepository;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.SudoersTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PermissionGapAndSudoersTest {

    @Test
    void sudoersTemplateContainsOnlyFourPrdCommands() {
        assertEquals(4, SudoersTemplate.COMMANDS.size());
        String content = SudoersTemplate.CONTENT;
        for (String cmd : SudoersTemplate.COMMANDS) {
            assertTrue(content.contains(cmd), "missing command: " + cmd);
        }
        assertFalse(content.contains("/bin/sh"));
        assertFalse(content.contains("/bin/bash"));
        assertFalse(content.contains("ALL=ALL"));
        assertTrue(content.contains("NOPASSWD: CMA_READONLY"));
        // 覆盖 CentOS/RHEL 与 Ubuntu/openEuler 常见绝对路径
        assertTrue(content.contains("/usr/sbin/ss -tunap"));
        assertTrue(content.contains("/usr/bin/ss -tunap"));
        assertTrue(content.contains("/usr/bin/netstat -tunap"));
        assertTrue(content.contains("/usr/bin/lsof -i -n -P"));
        assertTrue(content.contains("/usr/bin/cat /proc/*/cmdline"));
        // 交付给用户的内容不得包含需求编号、任务编号等开发过程文字
        assertFalse(content.contains("PRD"));
        assertFalse(content.contains("D-07"));
        assertFalse(content.contains("T3-"));
    }

    @Test
    void sshReportMarksAndClearsPermissionGap() {
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID nodeId = UUID.randomUUID();
        UUID hostId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-20T00:00:00Z");

        HostReportRepository hostRepo = mock(HostReportRepository.class);
        when(hostRepo.saveHost(eq(tenantId), eq(projectId), eq("10.0.0.9"), eq("app-1"),
                eq(HostSource.SSH), any(), any())).thenReturn(hostId);

        AtomicBoolean lastIncomplete = new AtomicBoolean(false);
        AtomicReference<String> lastReason = new AtomicReference<>();
        AgentHostSupportRepository support = new AgentHostSupportRepository() {
            @Override
            public List<KnownHost> findByProject(UUID t, UUID p) { return List.of(); }
            @Override
            public int countFallbackHosts(UUID t, UUID p, Collection<String> targets) { return 0; }
            @Override
            public Optional<UUID> findHostIdByTarget(UUID t, UUID p, String target) { return Optional.of(hostId); }
            @Override
            public void recordCapabilities(UUID t, UUID p, UUID h, String mode, boolean fallback, String r) {}
            @Override
            public void recordPermissionGap(UUID t, UUID p, UUID h, boolean incomplete, String reason) {
                lastIncomplete.set(incomplete);
                lastReason.set(reason);
            }
        };

        CollectTaskReportService svc = new CollectTaskReportService(
                mock(CollectTaskRepository.class),
                hostRepo,
                mock(MiddlewareDetectionService.class),
                mock(ActiveProjectGuard.class),
                mock(CredentialService.class),
                mock(CredentialReleaseExecutor.class),
                new ObjectMapper(),
                Clock.fixed(now, ZoneOffset.UTC)
        );
        svc.setAgentHostSupport(support);

        String gapPayload = "{\"gaps\":[{\"item\":\"network_process\",\"reason\":\"sudo unavailable or permission denied\"}]}";
        svc.applyHostBatch(tenantId, projectId, nodeId, "t1",
                List.of(new HostReport("10.0.0.9", "app-1", "ssh", gapPayload, now)));
        assertTrue(lastIncomplete.get());
        assertTrue(lastReason.get().contains("network_process"));

        String cleanPayload = "{\"gaps\":[]}";
        svc.applyHostBatch(tenantId, projectId, nodeId, "t2",
                List.of(new HostReport("10.0.0.9", "app-1", "ssh", cleanPayload, now)));
        assertFalse(lastIncomplete.get());
    }
}
