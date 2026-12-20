package com.cma.discovery.app;

import com.cma.common.TokenDigests;
import com.cma.discovery.domain.AgentDeployResult;
import com.cma.discovery.domain.AgentHostSupportRepository;
import com.cma.discovery.domain.AgentHostSupportRepository.KnownHost;
import com.cma.discovery.domain.AgentInstallToken;
import com.cma.discovery.domain.AgentInstallTokenRepository;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskDispatch;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.CredentialType;
import com.cma.discovery.domain.NodeTaskChannel;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentInstallServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-20T02:00:00Z");
    private final UUID tenantId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID nodeId = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();

    private AgentInstallTokenRepository tokenRepo;
    private AgentHostSupportRepository hostRepo;
    private CollectTaskRepository taskRepo;
    private CredentialRepository credRepo;
    private NodeTaskChannel channel;
    private ActiveProjectGuard guard;
    private AuditService audit;
    private AgentInstallService service;

    @BeforeEach
    void setUp() {
        tokenRepo = mock(AgentInstallTokenRepository.class);
        hostRepo = mock(AgentHostSupportRepository.class);
        taskRepo = mock(CollectTaskRepository.class);
        credRepo = mock(CredentialRepository.class);
        channel = mock(NodeTaskChannel.class);
        guard = mock(ActiveProjectGuard.class);
        audit = mock(AuditService.class);
        service = new AgentInstallService(tokenRepo, hostRepo, taskRepo, credRepo, channel, guard, audit,
                Clock.fixed(NOW, ZoneOffset.UTC), "10.0.0.10:8443", "https://cma.example.com");
    }

    @Test
    void createInstallTokenStoresOnlyDigestAndValidFor7Days() {
        var created = service.createInstallToken(tenantId, projectId, actor,
                new AgentInstallService.CreateTokenCommand(nodeId, 50, null, null));

        ArgumentCaptor<AgentInstallToken> tokenCap = ArgumentCaptor.forClass(AgentInstallToken.class);
        ArgumentCaptor<String> hashCap = ArgumentCaptor.forClass(String.class);
        verify(tokenRepo).insert(tokenCap.capture(), hashCap.capture());
        verify(guard).requireWritable(projectId);
        verify(audit).record(eq(tenantId), eq(actor), eq(projectId),
                eq(AuditActions.AGENT_INSTALL_TOKEN), eq(created.id().toString()), any());

        assertEquals(NOW.plus(Duration.ofDays(7)), created.expiresAt());
        assertEquals(50, created.maxUses());
        assertNotEquals(created.token(), hashCap.getValue());
        assertEquals(TokenDigests.sha256Hex(created.token()), hashCap.getValue());
        assertTrue(created.installCommand().contains("--token " + created.token()));
        assertTrue(created.installCommand().contains("--server 10.0.0.10:8443"));
    }

    @Test
    void deploySkipsUnsupportedSystemsAndCountsFallbackHosts() {
        when(credRepo.find(tenantId, projectId, "ssh-main")).thenReturn(Optional.of(
                new CredentialMetadata(tenantId, projectId, "ssh-main", CredentialType.SSH_PASSWORD,
                        nodeId, false, NOW, NOW)));
        when(hostRepo.findByProject(tenantId, projectId)).thenReturn(List.of(
                new KnownHost(UUID.randomUUID(), "10.0.1.1", "centos6", "CentOS", "6.10", false),
                new KnownHost(UUID.randomUUID(), "10.0.1.2", "win2008", "Windows Server 2008 R2", "6.1", false),
                new KnownHost(UUID.randomUUID(), "10.0.1.3", "centos7", "CentOS", "7.9", true),
                new KnownHost(UUID.randomUUID(), "10.0.1.4", "ubuntu22", "Ubuntu", "22.04", false)));
        when(hostRepo.countFallbackHosts(eq(tenantId), eq(projectId), any())).thenReturn(1);

        AgentDeployResult result = service.deploy(tenantId, projectId, actor,
                new AgentInstallService.DeployCommand(
                        nodeId, "ssh", List.of("10.0.1.1", "10.0.1.2", "10.0.1.3", "10.0.1.4"),
                        "ssh-main", List.of(), 20, true));

        assertNotNull(result.deployTaskId());
        assertNotNull(result.agentlessTaskId());
        assertNotNull(result.tokenId());
        assertEquals(NOW.plus(Duration.ofDays(7)), result.tokenExpiresAt());
        assertEquals(List.of("10.0.1.3", "10.0.1.4"), result.supportedTargets());
        assertEquals(2, result.unsupportedSkippedCount());
        assertEquals(2, result.agentlessFallbackCount());
        assertEquals(1, result.ebpfFallbackCount());

        verify(taskRepo, times(2)).insert(any(CollectTask.class));
        ArgumentCaptor<CollectTaskDispatch> dispatchCap = ArgumentCaptor.forClass(CollectTaskDispatch.class);
        verify(channel, times(2)).dispatch(eq(tenantId), eq(projectId), eq(nodeId), dispatchCap.capture());
        assertEquals("agent", dispatchCap.getAllValues().get(0).method());
        assertEquals("ssh", dispatchCap.getAllValues().get(1).method());
        verify(audit).record(eq(tenantId), eq(actor), eq(projectId),
                eq(AuditActions.AGENT_DEPLOY), eq(result.deployTaskId().toString()), any());
    }
}
