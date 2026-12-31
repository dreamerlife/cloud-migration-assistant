package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.common.TokenDigests;
import com.cma.discovery.domain.AgentControlRecord;
import com.cma.discovery.domain.AgentControlRepository;
import com.cma.discovery.domain.AgentDeployResult;
import com.cma.discovery.domain.AgentHostSupportRepository;
import com.cma.discovery.domain.AgentHostSupportRepository.KnownHost;
import com.cma.discovery.domain.AgentInstallToken;
import com.cma.discovery.domain.AgentInstallTokenRepository;
import com.cma.discovery.domain.AgentStatus;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskDispatch;
import com.cma.discovery.domain.CollectTaskJumpHost;
import com.cma.discovery.domain.CollectTaskOptions;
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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
    private AgentControlRepository controlRepo;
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
        controlRepo = mock(AgentControlRepository.class);
        taskRepo = mock(CollectTaskRepository.class);
        credRepo = mock(CredentialRepository.class);
        channel = mock(NodeTaskChannel.class);
        guard = mock(ActiveProjectGuard.class);
        audit = mock(AuditService.class);
        service = new AgentInstallService(tokenRepo, hostRepo, controlRepo, taskRepo, credRepo, channel, guard,
                audit, Clock.fixed(NOW, ZoneOffset.UTC), "10.0.0.10:8443", "https://cma.example.com/", false, null);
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
        assertTrue(created.installCommand().contains(
                "https://cma.example.com/api/v1/public/agents/install.sh | sudo bash -s --"));
        assertTrue(created.installCommand().contains("--console https://cma.example.com"));
        assertTrue(created.installCommandWindows().startsWith(
                "& { "));
        assertTrue(created.installCommandWindows().contains(
                "https://cma.example.com/api/v1/public/agents/install.ps1"));
        assertTrue(created.installCommandWindows().contains("-Token '" + created.token() + "'"));
        assertTrue(created.installCommandWindows().contains("-Server '10.0.0.10:8443'"));
        assertTrue(created.installCommandWindows().contains("-Console 'https://cma.example.com'"));
        assertFalse(created.installCommandWindows().contains("ServerCertificateValidationCallback"));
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
        CollectTaskDispatch agentDispatch = dispatchCap.getAllValues().get(0);
        assertEquals("agent", agentDispatch.method());
        assertNotNull(agentDispatch.installToken());
        assertEquals(43, agentDispatch.installToken().length());
        assertNull(dispatchCap.getAllValues().get(1).installToken());
        assertEquals("ssh", dispatchCap.getAllValues().get(1).method());
        verify(audit).record(eq(tenantId), eq(actor), eq(projectId),
                eq(AuditActions.AGENT_DEPLOY), eq(result.deployTaskId().toString()), any());
    }

    @Test
    void deployRollsBackTokenAndTaskWhenNodeOffline() {
        when(credRepo.find(tenantId, projectId, "ssh-main")).thenReturn(Optional.of(
                new CredentialMetadata(tenantId, projectId, "ssh-main", CredentialType.SSH_PASSWORD,
                        nodeId, false, NOW, NOW)));
        when(hostRepo.findByProject(tenantId, projectId)).thenReturn(List.of());
        doThrow(new BizException(ErrorCode.NODE_OFFLINE)).when(channel)
                .dispatch(eq(tenantId), eq(projectId), eq(nodeId), any());

        BizException ex = org.junit.jupiter.api.Assertions.assertThrows(BizException.class, () ->
                service.deploy(tenantId, projectId, actor,
                        new AgentInstallService.DeployCommand(
                                nodeId, "ssh", List.of("10.0.1.4"), "ssh-main", List.of(), 20, true)));
        assertEquals(ErrorCode.NODE_OFFLINE, ex.errorCode());
        verify(tokenRepo).delete(eq(tenantId), eq(projectId), any());
        verify(taskRepo).delete(eq(tenantId), eq(projectId), any());
    }

    @Test
    void applyInstallReportsMarksFallbackHostAndCreatesAgentlessFallbackTask() {
        UUID hostId = UUID.randomUUID();
        UUID sourceTaskId = UUID.randomUUID();
        when(hostRepo.findHostIdByTarget(tenantId, projectId, "10.0.1.4")).thenReturn(Optional.of(hostId));
        CollectTaskOptions options = new CollectTaskOptions("ssh-main",
                List.of(new CollectTaskJumpHost("jump.example.com:22", "jump-key")), List.of(), 14, 20);
        CollectTask sourceTask = new CollectTask(sourceTaskId, tenantId, projectId, nodeId,
                "Agent 批量下发", "agent", List.of("10.0.1.4", "10.0.1.5"), options,
                CollectTaskStatus.RUNNING, 50, List.of(), actor, null, NOW, NOW, NOW, null);
        when(taskRepo.find(tenantId, projectId, sourceTaskId)).thenReturn(Optional.of(sourceTask));
        when(credRepo.find(tenantId, projectId, "ssh-main")).thenReturn(Optional.of(
                new CredentialMetadata(tenantId, projectId, "ssh-main", CredentialType.SSH_PASSWORD,
                        nodeId, false, NOW, NOW)));

        service.applyInstallReports(tenantId, projectId, nodeId, List.of(
                new AgentInstallService.InstallReport(sourceTaskId.toString(), "10.0.1.4", "installed", null,
                        "Ubuntu", "22.04", "x86_64", "poll", true, "kernel < 4.18", ""),
                new AgentInstallService.InstallReport(sourceTaskId.toString(), "10.0.1.5", "skipped_agentless",
                        "PRD 3.2.2 不支持 CentOS 6.10", "CentOS", "6.10", "x86_64", "", false, null, "")));
        verify(guard).requireWritable(projectId);

        verify(hostRepo).recordCapabilities(tenantId, projectId, hostId, "poll", true, "kernel < 4.18");

        ArgumentCaptor<CollectTask> taskCap = ArgumentCaptor.forClass(CollectTask.class);
        verify(taskRepo).insert(taskCap.capture());
        CollectTask fallback = taskCap.getValue();
        assertEquals("ssh", fallback.method());
        assertEquals(List.of("10.0.1.5"), fallback.targets());
        assertEquals("ssh-main", fallback.options().credentialAlias());
        assertEquals(1, fallback.options().jumpHosts().size());
        ArgumentCaptor<CollectTaskDispatch> dispatchCap = ArgumentCaptor.forClass(CollectTaskDispatch.class);
        verify(channel).dispatch(eq(tenantId), eq(projectId), eq(nodeId), dispatchCap.capture());
        assertEquals("ssh", dispatchCap.getValue().method());
        assertEquals(List.of("10.0.1.5"), dispatchCap.getValue().targets());
        verify(audit).record(eq(tenantId), eq(actor), eq(projectId), eq(AuditActions.AGENT_DEPLOY),
                eq(fallback.id().toString()), any());
    }

    @Test
    void applyInstallReportsSwallowsFallbackCreationFailure() {
        UUID sourceTaskId = UUID.randomUUID();
        CollectTaskOptions options = new CollectTaskOptions("ssh-main",
                List.of(new CollectTaskJumpHost("jump.example.com:22", "jump-key")), List.of(), 14, 20);
        CollectTask sourceTask = new CollectTask(sourceTaskId, tenantId, projectId, nodeId,
                "Agent 批量下发", "agent", List.of("10.0.1.4", "10.0.1.5"), options,
                CollectTaskStatus.RUNNING, 50, List.of(), actor, null, NOW, NOW, NOW, null);
        when(taskRepo.find(tenantId, projectId, sourceTaskId)).thenReturn(Optional.of(sourceTask));
        when(credRepo.find(tenantId, projectId, "ssh-main")).thenReturn(Optional.of(
                new CredentialMetadata(tenantId, projectId, "ssh-main", CredentialType.SSH_PASSWORD,
                        nodeId, true, NOW, NOW)));
        doThrow(new BizException(ErrorCode.CONFLICT, "自动删除凭据无法用于本次采集"))
                .when(taskRepo).insert(any(CollectTask.class));

        assertDoesNotThrow(() -> service.applyInstallReports(tenantId, projectId, nodeId, List.of(
                new AgentInstallService.InstallReport(sourceTaskId.toString(), "10.0.1.5", "skipped_agentless",
                        "PRD 3.2.2 不支持 CentOS 6.10", "CentOS", "6.10", "x86_64", "", false, null, ""))));
        verify(channel, never()).dispatch(any(), any(), any(), any());
        verify(audit).record(eq(tenantId), eq(actor), eq(projectId), eq(AuditActions.AGENT_DEPLOY),
                eq(sourceTaskId.toString()), org.mockito.ArgumentMatchers.argThat(
                        detail -> "failed".equals(detail.get("result"))));
    }

    @Test
    void applyInstallReportsSkipsFallbackWhenSourceTaskMissing() {
        when(hostRepo.findHostIdByTarget(eq(tenantId), eq(projectId), any())).thenReturn(Optional.empty());
        service.applyInstallReports(tenantId, projectId, nodeId, List.of(
                new AgentInstallService.InstallReport(UUID.randomUUID().toString(), "10.0.1.9",
                        "skipped_agentless", "不支持", "CentOS", "6.10", "x86_64", "", false, null, "")));
        verify(taskRepo, times(0)).insert(any(CollectTask.class));
        verify(channel, times(0)).dispatch(any(), any(), any(), any());
    }

    @Test
    void installInfoExposesConfiguredDefaultsAndInsecureIsAppliedToCommand() {
        assertEquals("10.0.0.10:8443", service.installInfo().serverAddr());
        assertEquals("https://cma.example.com", service.installInfo().consoleUrl());
        assertFalse(service.installInfo().insecure());

        var created = service.createInstallToken(tenantId, projectId, actor,
                new AgentInstallService.CreateTokenCommand(nodeId, 1, null, null, true));
        assertTrue(created.installCommand().startsWith(
                "curl -fsSL -k https://cma.example.com/api/v1/public/agents/install.sh | sudo bash -s --"));
        assertTrue(created.installCommand().endsWith("--console https://cma.example.com --insecure"));
        assertFalse(created.installCommandWindows().contains("ServerCertificateValidationCallback"));
        assertFalse(created.installCommandWindows().contains("-Insecure"));
        assertTrue(created.installCommandWindows().contains("X-Content-SHA256"));
        assertTrue(created.installCommandWindows().indexOf("Get-FileHash")
                < created.installCommandWindows().indexOf("scriptblock"));
    }

    @Test
    void plainHttpOffersLinuxOnly() {
        var created = service.createInstallToken(tenantId, projectId, actor,
                new AgentInstallService.CreateTokenCommand(nodeId, 1, null, "http://console"));
        assertTrue(created.installCommandWindows().isEmpty());
        assertTrue(created.installCommand().contains("install.sh"));
    }

    @Test
    void createInstallTokenRejectsBlankAddressWhenDefaultsNotConfigured() {
        AgentInstallService unconfigured = new AgentInstallService(tokenRepo, hostRepo, controlRepo, taskRepo,
                credRepo, channel, guard, audit, Clock.fixed(NOW, ZoneOffset.UTC), "", "", false, null);
        assertTrue(unconfigured.installInfo().serverAddr().isEmpty());
        BizException noServer = assertThrows(BizException.class, () -> unconfigured.createInstallToken(
                tenantId, projectId, actor, new AgentInstallService.CreateTokenCommand(nodeId, 1, null,
                        "https://cma.example.com", null)));
        assertEquals(ErrorCode.BAD_REQUEST, noServer.errorCode());
        BizException noConsole = assertThrows(BizException.class, () -> unconfigured.createInstallToken(
                tenantId, projectId, actor, new AgentInstallService.CreateTokenCommand(nodeId, 1,
                        "10.0.0.10:8443", null, null)));
        assertEquals(ErrorCode.BAD_REQUEST, noConsole.errorCode());
        verify(tokenRepo, times(0)).insert(any(), any());
    }

    @Test
    void createInstallTokenRejectsUnsafeServerOrConsoleUrl() {
        BizException badServer = assertThrows(BizException.class, () ->
                service.createInstallToken(tenantId, projectId, actor,
                        new AgentInstallService.CreateTokenCommand(nodeId, 1, "10.0.0.1; rm -rf /", null)));
        assertEquals(ErrorCode.BAD_REQUEST, badServer.errorCode());
        BizException badConsole = assertThrows(BizException.class, () ->
                service.createInstallToken(tenantId, projectId, actor,
                        new AgentInstallService.CreateTokenCommand(nodeId, 1, null, "ftp://cma.example.com")));
        assertEquals(ErrorCode.BAD_REQUEST, badConsole.errorCode());
        verify(tokenRepo, times(0)).insert(any(), any());
    }

    @Test
    void deployRejectsAutoDeleteCredentialsForMainAndJump() {
        when(credRepo.find(tenantId, projectId, "temp")).thenReturn(Optional.of(
                new CredentialMetadata(tenantId, projectId, "temp", CredentialType.SSH_PASSWORD,
                        nodeId, true, NOW, NOW)));
        BizException main = assertThrows(BizException.class, () ->
                service.deploy(tenantId, projectId, actor,
                        new AgentInstallService.DeployCommand(
                                nodeId, "ssh", List.of("10.0.1.4"), "temp", List.of(), 20, true)));
        assertEquals(ErrorCode.BAD_REQUEST, main.errorCode());
        assertTrue(main.getMessage().contains("保留"));

        when(credRepo.find(tenantId, projectId, "ssh-main")).thenReturn(Optional.of(
                new CredentialMetadata(tenantId, projectId, "ssh-main", CredentialType.SSH_PASSWORD,
                        nodeId, false, NOW, NOW)));
        when(credRepo.find(tenantId, projectId, "jump-temp")).thenReturn(Optional.of(
                new CredentialMetadata(tenantId, projectId, "jump-temp", CredentialType.SSH_KEY,
                        nodeId, true, NOW, NOW)));
        BizException jump = assertThrows(BizException.class, () ->
                service.deploy(tenantId, projectId, actor,
                        new AgentInstallService.DeployCommand(nodeId, "ssh", List.of("10.0.1.4"),
                                "ssh-main", List.of(new CollectTaskJumpHost("jump.example.com:22", "jump-temp")),
                                20, true)));
        assertEquals(ErrorCode.BAD_REQUEST, jump.errorCode());
        assertTrue(jump.getMessage().contains("保留"));

        verify(channel, never()).dispatch(any(), any(), any(), any());
        verify(tokenRepo, never()).insert(any(), any());
    }

    @Test
    void deployRejectsNonSshCredentialForSshChannel() {
        when(credRepo.find(tenantId, projectId, "cloud-ro")).thenReturn(Optional.of(
                new CredentialMetadata(tenantId, projectId, "cloud-ro", CredentialType.CLOUD_AK_SK,
                        nodeId, false, NOW, NOW)));
        BizException ex = assertThrows(BizException.class, () ->
                service.deploy(tenantId, projectId, actor,
                        new AgentInstallService.DeployCommand(
                                nodeId, "ssh", List.of("10.0.1.4"), "cloud-ro", List.of(), 20, true)));
        assertEquals(ErrorCode.BAD_REQUEST, ex.errorCode());
    }

    @Test
    void controlAgentTargetsReportingNodeAndAudits() {
        UUID hostId = UUID.randomUUID();
        when(hostRepo.findAgentState(tenantId, projectId, hostId)).thenReturn(Optional.of(
                new AgentHostSupportRepository.HostAgentState(AgentStatus.INSTALLED, nodeId, "10.0.1.4")));
        AgentInstallService.AgentControlResult result = service.controlAgent(
                tenantId, projectId, actor, hostId, "uninstall");
        // 下发成功仅返回 issued（待 Agent 确认），不把下发等同于执行成功。
        assertEquals(hostId, result.hostId());
        assertEquals("10.0.1.4", result.hostIp());
        assertEquals("uninstall", result.action());
        assertEquals(AgentControlRecord.STATUS_ISSUED, result.status());
        assertNotNull(result.controlId());
        assertEquals(NOW, result.issuedAt());
        assertEquals(NOW.plus(AgentInstallService.CONTROL_TTL), result.expiresAt());
        assertNull(result.error());
        assertNull(result.completedAt());
        verify(guard).requireWritable(projectId);
        verify(channel).agentControl(tenantId, projectId, nodeId, "10.0.1.4", "uninstall",
                UUID.fromString(result.controlId()), NOW, NOW.plus(AgentInstallService.CONTROL_TTL));
        ArgumentCaptor<AgentControlRecord> recordCap = ArgumentCaptor.forClass(AgentControlRecord.class);
        verify(controlRepo).insert(recordCap.capture());
        assertEquals(AgentControlRecord.STATUS_ISSUED, recordCap.getValue().status());
        assertEquals(UUID.fromString(result.controlId()), recordCap.getValue().id());
        verify(audit).record(eq(tenantId), eq(actor), eq(projectId), eq(AuditActions.AGENT_CONTROL),
                eq(hostId.toString()), any());

        BizException badAction = assertThrows(BizException.class, () ->
                service.controlAgent(tenantId, projectId, actor, hostId, "reboot"));
        assertEquals(ErrorCode.BAD_REQUEST, badAction.errorCode());
        when(hostRepo.findAgentState(tenantId, projectId, hostId)).thenReturn(Optional.empty());
        BizException missing = assertThrows(BizException.class, () ->
                service.controlAgent(tenantId, projectId, actor, hostId, "stop"));
        assertEquals(ErrorCode.NOT_FOUND, missing.errorCode());
    }

    @Test
    void controlStatusReportsExpiredWhenUnconfirmedPastDeadline() {
        UUID hostId = UUID.randomUUID();
        UUID controlId = UUID.randomUUID();
        when(controlRepo.find(tenantId, projectId, controlId)).thenReturn(Optional.of(new AgentControlRecord(
                controlId, tenantId, projectId, hostId, nodeId, "10.0.1.4", "stop",
                AgentControlRecord.STATUS_ISSUED, null, actor, NOW.minusSeconds(200),
                NOW.minusSeconds(80), null)));
        AgentInstallService.AgentControlResult expired = service.controlStatus(tenantId, projectId, controlId);
        assertEquals(AgentControlRecord.STATUS_EXPIRED, expired.status());
        assertNull(expired.completedAt());

        when(controlRepo.find(tenantId, projectId, controlId)).thenReturn(Optional.of(new AgentControlRecord(
                controlId, tenantId, projectId, hostId, nodeId, "10.0.1.4", "stop",
                AgentControlRecord.STATUS_COMPLETED, null, actor, NOW.minusSeconds(30),
                NOW.plusSeconds(90), NOW.minusSeconds(20))));
        AgentInstallService.AgentControlResult completed = service.controlStatus(tenantId, projectId, controlId);
        assertEquals(AgentControlRecord.STATUS_COMPLETED, completed.status());
        assertEquals(NOW.minusSeconds(20), completed.completedAt());

        when(controlRepo.find(tenantId, projectId, controlId)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.controlStatus(tenantId, projectId, controlId)).errorCode());
    }

    @Test
    void applyControlResultCompletesMatchingInstructionOnly() {
        UUID controlId = UUID.randomUUID();
        when(controlRepo.complete(tenantId, projectId, controlId, nodeId, "10.0.1.4", false,
                "Agent 目录归属校验未通过", NOW)).thenReturn(1);
        assertTrue(service.applyControlResult(tenantId, projectId, nodeId, controlId.toString(), "10.0.1.4",
                false, "Agent 目录归属校验未通过"));
        // 重复/乱序回执、非法标识与主机不匹配不生效
        when(controlRepo.complete(tenantId, projectId, controlId, nodeId, "10.0.1.4", true, null, NOW)).thenReturn(0);
        assertFalse(service.applyControlResult(tenantId, projectId, nodeId, controlId.toString(), "10.0.1.4", true, null));
        assertFalse(service.applyControlResult(tenantId, projectId, nodeId, "not-a-uuid", "10.0.1.4", true, null));
        assertFalse(service.applyControlResult(tenantId, projectId, nodeId, controlId.toString(), "", true, null));
        verify(controlRepo, never()).complete(eq(tenantId), eq(projectId), eq(controlId), eq(nodeId), eq("10.0.1.5"),
                anyBoolean(), any(), any());
        verify(hostRepo, never()).recordAgentControl(any(), any(), any());
    }

    @Test
    void controlAgentRejectsUninstalledHost() {
        UUID hostId = UUID.randomUUID();
        when(hostRepo.findAgentState(tenantId, projectId, hostId)).thenReturn(Optional.of(
                new AgentHostSupportRepository.HostAgentState(AgentStatus.UNINSTALLED, nodeId, "10.0.1.4")));

        BizException error = assertThrows(BizException.class,
                () -> service.controlAgent(tenantId, projectId, actor, hostId, "uninstall"));

        assertEquals(ErrorCode.CONFLICT, error.errorCode());
        assertEquals("Agent 已卸载，请重新安装后再操作", error.getMessage());
        verify(channel, never()).agentControl(any(), any(), any(), any(), any(), any(), any(), any());
        verify(controlRepo, never()).insert(any());
    }

    @Test
    void controlAgentStillAllowsStopForInstalledAndStoppedHosts() {
        UUID hostId = UUID.randomUUID();
        when(hostRepo.findAgentState(tenantId, projectId, hostId)).thenReturn(Optional.of(
                new AgentHostSupportRepository.HostAgentState(AgentStatus.STOPPED, nodeId, "10.0.1.4")));

        AgentInstallService.AgentControlResult result = service.controlAgent(tenantId, projectId, actor, hostId,
                "uninstall");

        assertEquals(AgentControlRecord.STATUS_ISSUED, result.status());
        verify(channel).agentControl(eq(tenantId), eq(projectId), eq(nodeId), eq("10.0.1.4"), eq("uninstall"),
                eq(UUID.fromString(result.controlId())), eq(NOW), eq(NOW.plus(AgentInstallService.CONTROL_TTL)));
    }

    @Test
    void successfulControlResultsUpdateHostAgentStatus() {
        UUID hostId = UUID.randomUUID();
        UUID stopId = UUID.randomUUID();
        when(controlRepo.complete(tenantId, projectId, stopId, nodeId, "10.0.1.4", true, null, NOW)).thenReturn(1);
        when(controlRepo.find(tenantId, projectId, stopId)).thenReturn(Optional.of(new AgentControlRecord(
                stopId, tenantId, projectId, hostId, nodeId, "10.0.1.4", "stop", AgentControlRecord.STATUS_ISSUED,
                null, actor, NOW.minusSeconds(10), NOW.plusSeconds(90), null)));

        assertTrue(service.applyControlResult(tenantId, projectId, nodeId, stopId.toString(), "10.0.1.4", true, null));
        verify(hostRepo).recordAgentControl(any(AgentControlRecord.class), eq(AgentStatus.STOPPED), eq(NOW));

        UUID uninstallId = UUID.randomUUID();
        when(controlRepo.complete(tenantId, projectId, uninstallId, nodeId, "10.0.1.4", true, null, NOW)).thenReturn(1);
        when(controlRepo.find(tenantId, projectId, uninstallId)).thenReturn(Optional.of(new AgentControlRecord(
                uninstallId, tenantId, projectId, hostId, nodeId, "10.0.1.4", "uninstall",
                AgentControlRecord.STATUS_ISSUED, null, actor, NOW.minusSeconds(10), NOW.plusSeconds(90), null)));

        assertTrue(service.applyControlResult(tenantId, projectId, nodeId, uninstallId.toString(), "10.0.1.4", true, null));
        verify(hostRepo).recordAgentControl(any(AgentControlRecord.class), eq(AgentStatus.UNINSTALLED), eq(NOW));
    }
}
