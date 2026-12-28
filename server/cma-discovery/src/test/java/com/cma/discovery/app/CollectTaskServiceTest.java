package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.FieldViolation;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.AgentInstallToken;
import com.cma.discovery.domain.AgentInstallTokenRepository;
import com.cma.discovery.domain.CollectTaskDispatch;
import com.cma.discovery.domain.CollectTaskFailure;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T2-07 采集任务用例：创建校验与下发、节点离线回滚、重试只针对失败主机、取消、归档拒绝 */
@ExtendWith(MockitoExtension.class)
class CollectTaskServiceTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final UUID OTHER_NODE = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");

    @Mock
    private CollectTaskRepository repository;
    @Mock
    private CredentialRepository credentialRepository;
    @Mock
    private AgentInstallTokenRepository agentTokens;
    @Mock
    private NodeTaskChannel channel;
    @Mock
    private ActiveProjectGuard projectGuard;
    @Mock
    private AuditService audit;

    private CollectTaskService service;

    @BeforeEach
    void setUp() {
        service = new CollectTaskService(repository, credentialRepository, agentTokens, channel, projectGuard, audit,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void credential(String alias, UUID nodeId, CredentialType type) {
        org.mockito.Mockito.lenient().when(credentialRepository.find(TENANT, PROJECT, alias))
                .thenReturn(Optional.of(new CredentialMetadata(TENANT, PROJECT, alias, type, nodeId, false, NOW, NOW)));
    }

    private CollectTaskService.CreateCommand samplingCommand() {
        return new CollectTaskService.CreateCommand("sample", NODE, "ssh", List.of("10.0.0.1"), "main",
                List.of(new CollectTaskJumpHost("jump", "hop")), List.of(), null, null, true);
    }

    @Test
    void continuousSamplingRejectsTemporaryMainAndJumpCredentialsBeforeDispatch() {
        var command = samplingCommand();
        credential("hop", NODE, CredentialType.SSH_KEY);
        for (String alias : List.of("main", "hop")) {
            when(credentialRepository.find(TENANT, PROJECT, alias)).thenReturn(Optional.of(
                    new CredentialMetadata(TENANT, PROJECT, alias, CredentialType.SSH_KEY, NODE, true, NOW, NOW)));
            BizException error = assertThrows(BizException.class, () -> service.create(TENANT, PROJECT, ACTOR, command));
            assertEquals(ErrorCode.BAD_REQUEST, error.errorCode());
            assertEquals(alias.equals("main") ? "credentialAlias" : "jumpHosts[0].credentialAlias",
                    ((FieldViolation) ((List<?>) error.data()).getFirst()).field());
            credential(alias, NODE, CredentialType.SSH_KEY);
        }
        verify(repository, never()).insert(any());
        verify(channel, never()).dispatch(any(), any(), any(), any());
    }

    @Test
    void explicitIntentAndPeriodSurviveDispatchAndRetry() {
        credential("main", NODE, CredentialType.SSH_KEY);
        credential("hop", NODE, CredentialType.SSH_KEY);
        var created = service.create(TENANT, PROJECT, ACTOR, samplingCommand());
        assertTrue(created.options().samplingEnabled());
        assertEquals(14, created.options().perfDays());
        assertEquals(Set.of("main", "hop"), created.options().credentialVersions().keySet());
        var sent = ArgumentCaptor.forClass(CollectTaskDispatch.class);
        verify(channel).dispatch(eq(TENANT), eq(PROJECT), eq(NODE), sent.capture());
        assertTrue(sent.getValue().samplingEnabled());
        var failed = created.withReported(CollectTaskStatus.FAILED, 100,
                List.of(new CollectTaskFailure("10.0.0.1", "connect_timeout", "")), NOW);
        when(repository.find(TENANT, PROJECT, created.id())).thenReturn(Optional.of(failed));
        assertTrue(service.retry(TENANT, PROJECT, ACTOR, created.id()).options().samplingEnabled());
    }

    private CollectTaskService.CreateCommand sshCommand() {
        return new CollectTaskService.CreateCommand("生产采集", NODE, "ssh", List.of("10.0.0.2", "10.0.0.1"),
                "prod-ssh", List.of(new CollectTaskJumpHost("JUMP:22", "jump-ssh")), List.of("system", "system"),
                14, 100, false);
    }

    @Test
    void createsResolvesTargetsPersistsAndDispatchesCollectTask() {
        credential("prod-ssh", NODE, CredentialType.SSH_KEY);
        credential("jump-ssh", NODE, CredentialType.SSH_PASSWORD);

        CollectTask created = service.create(TENANT, PROJECT, ACTOR, sshCommand());

        verify(projectGuard).requireWritable(PROJECT);
        assertEquals(CollectTaskStatus.PENDING, created.status());
        assertEquals(0, created.percent());
        assertEquals(ACTOR, created.createdBy());
        assertNull(created.retryOf());
        assertEquals(List.of("10.0.0.2", "10.0.0.1"), created.targets());
        assertEquals("prod-ssh", created.options().credentialAlias());
        assertEquals(List.of("jump:22"), created.options().jumpHosts().stream()
                .map(CollectTaskJumpHost::address).toList());
        assertEquals(List.of("system"), created.options().items(), "采集项去重");
        assertEquals(14, created.options().perfDays());
        assertEquals(100, created.options().concurrency());
        assertEquals(NOW, created.createdAt());
        assertEquals(NOW, created.updatedAt());
        assertNull(created.startedAt());
        assertNull(created.finishedAt());

        verify(repository).insert(created);
        ArgumentCaptor<CollectTaskDispatch> dispatch = ArgumentCaptor.forClass(CollectTaskDispatch.class);
        verify(channel).dispatch(eq(TENANT), eq(PROJECT), eq(NODE), dispatch.capture());
        assertEquals(created.id().toString(), dispatch.getValue().taskId());
        assertEquals(PROJECT.toString(), dispatch.getValue().projectId());
        assertEquals("ssh", dispatch.getValue().method());
        assertEquals(List.of("10.0.0.2", "10.0.0.1"), dispatch.getValue().targets());
        assertEquals("prod-ssh", dispatch.getValue().credentialAlias());
        assertEquals(ACTOR.toString(), dispatch.getValue().operator());
        verify(repository, never()).delete(any(), any(), any());
    }

    @Test
    void createAppliesDefaultsWhenOptionalFieldsMissing() {
        credential("prod-ssh", NODE, CredentialType.SSH_PASSWORD);
        CollectTask created = service.create(TENANT, PROJECT, ACTOR,
                new CollectTaskService.CreateCommand("默认参数", NODE, "ssh", List.of("10.0.0.1"), "prod-ssh",
                        null, null, null, null, false));

        assertFalse(created.options().samplingEnabled());
        assertEquals(CollectTaskOptions.DEFAULT_PERF_DAYS, created.options().perfDays());
        assertEquals(CollectTaskOptions.DEFAULT_CONCURRENCY, created.options().concurrency());
        assertTrue(created.options().jumpHosts().isEmpty());
        assertTrue(created.options().items().isEmpty());
    }

    @Test
    void createRejectsInvalidFieldsBeforePersistingOrDispatching() {
        credential("prod-ssh", NODE, CredentialType.SSH_PASSWORD);
        List<CollectTaskService.CreateCommand> bad = List.of(
                new CollectTaskService.CreateCommand(" ", NODE, "ssh", List.of("10.0.0.1"), "prod-ssh", null, null,
                        null, null, false),
                new CollectTaskService.CreateCommand("n", null, "ssh", List.of("10.0.0.1"), "prod-ssh", null, null,
                        null, null, false),
                new CollectTaskService.CreateCommand("n", NODE, "telnet", List.of("10.0.0.1"), "prod-ssh", null,
                        null, null, null, false),
                new CollectTaskService.CreateCommand("n", NODE, "ssh", List.of("bad host"), "prod-ssh", null, null,
                        null, null, false),
                new CollectTaskService.CreateCommand("n", NODE, "ssh", List.of("10.0.0.1"), "missing", null, null,
                        null, null, false),
                new CollectTaskService.CreateCommand("n", OTHER_NODE, "ssh", List.of("10.0.0.1"), "prod-ssh", null,
                        null, null, null, false),
                new CollectTaskService.CreateCommand("n", NODE, "winrm", List.of("10.0.0.1"), "prod-ssh", null, null,
                        null, null, false),
                new CollectTaskService.CreateCommand("n", NODE, "ssh", List.of("10.0.0.1"), "prod-ssh",
                        List.of(new CollectTaskJumpHost("jump:22", "missing-jump")), null, null, null, false),
                new CollectTaskService.CreateCommand("n", NODE, "winrm", List.of("10.0.0.1"), "winrm-cred",
                        List.of(new CollectTaskJumpHost("jump:22", "prod-ssh")), null, null, null, false),
                new CollectTaskService.CreateCommand("n", NODE, "ssh", List.of("10.0.0.1"), "prod-ssh", null, null,
                        8, null, false),
                new CollectTaskService.CreateCommand("n", NODE, "ssh", List.of("10.0.0.1"), "prod-ssh", null, null,
                        null, 201, false),
                new CollectTaskService.CreateCommand("n", NODE, "ssh", List.of("10.0.0.1"), "prod-ssh", null,
                        List.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k", "l", "m", "n", "o", "p", "q",
                                "r", "s", "t", "u", "v", "w", "x", "y", "z", "aa", "ab", "ac", "ad", "ae", "af",
                                "ag"), null, null, false));
        org.mockito.Mockito.lenient().when(credentialRepository.find(TENANT, PROJECT, "winrm-cred")).thenReturn(
                Optional.of(new CredentialMetadata(TENANT, PROJECT, "winrm-cred", CredentialType.WINRM_PASSWORD, NODE,
                        false, NOW, NOW)));

        for (CollectTaskService.CreateCommand command : bad) {
            BizException error = assertThrows(BizException.class,
                    () -> service.create(TENANT, PROJECT, ACTOR, command), String.valueOf(command));
            assertEquals(ErrorCode.BAD_REQUEST, error.errorCode(), String.valueOf(command));
        }
        verify(repository, never()).insert(any());
        verify(channel, never()).dispatch(any(), any(), any(), any());
    }

    @Test
    void createRejectsMoreThan500TargetsWith40002() {
        BizException error = assertThrows(BizException.class, () -> service.create(TENANT, PROJECT, ACTOR,
                new CollectTaskService.CreateCommand("n", NODE, "ssh", List.of("10.0.0.0/23"), "prod-ssh", null, null,
                        null, null, false)));
        assertEquals(ErrorCode.TOO_MANY_TARGETS, error.errorCode());
        verify(repository, never()).insert(any());
    }

    @Test
    void createRemovesTaskWhenDispatchFails() {
        credential("prod-ssh", NODE, CredentialType.SSH_PASSWORD);
        doThrow(new BizException(ErrorCode.NODE_OFFLINE, "节点离线"))
                .when(channel).dispatch(any(), any(), any(), any());

        BizException error = assertThrows(BizException.class, () -> service.create(TENANT, PROJECT, ACTOR,
                new CollectTaskService.CreateCommand("n", NODE, "ssh", List.of("10.0.0.1"), "prod-ssh", null, null,
                        null, null, false)));

        assertEquals(ErrorCode.NODE_OFFLINE, error.errorCode());
        ArgumentCaptor<CollectTask> inserted = ArgumentCaptor.forClass(CollectTask.class);
        verify(repository).insert(inserted.capture());
        verify(repository).delete(TENANT, PROJECT, inserted.getValue().id());
    }

    @Test
    void createRejectedWhenProjectArchived() {
        doThrow(new BizException(ErrorCode.PROJECT_ARCHIVED)).when(projectGuard).requireWritable(PROJECT);
        BizException error = assertThrows(BizException.class,
                () -> service.create(TENANT, PROJECT, ACTOR, sshCommand()));
        assertEquals(ErrorCode.PROJECT_ARCHIVED, error.errorCode());
        verify(repository, never()).insert(any());
    }

    @Test
    void retryCreatesNewTaskOnlyForFailedTargets() {
        credential("prod-ssh", NODE, CredentialType.SSH_PASSWORD);
        UUID originalId = UUID.randomUUID();
        CollectTask original = new CollectTask(originalId, TENANT, PROJECT, NODE, "生产采集", "ssh",
                List.of("10.0.0.1", "10.0.0.2", "10.0.0.3"),
                new CollectTaskOptions("prod-ssh", List.of(), List.of("system"), 7, 50),
                CollectTaskStatus.COMPLETED, 100,
                List.of(new CollectTaskFailure("10.0.0.2", "connect_timeout", "timeout"),
                        new CollectTaskFailure("10.0.0.2", "connect_timeout", "timeout"),
                        new CollectTaskFailure("10.0.0.3", "credential_invalid", "bad password")),
                ACTOR, null, NOW.minusSeconds(60), NOW.minusSeconds(10), NOW.minusSeconds(50), NOW.minusSeconds(10));
        when(repository.find(TENANT, PROJECT, originalId)).thenReturn(Optional.of(original));

        CollectTask retry = service.retry(TENANT, PROJECT, ACTOR, originalId);

        assertEquals(originalId, retry.retryOf());
        assertEquals(List.of("10.0.0.2", "10.0.0.3"), retry.targets(), "只重试失败主机并去重");
        assertEquals("生产采集（重试）", retry.name());
        assertEquals(CollectTaskStatus.PENDING, retry.status());
        assertEquals("prod-ssh", retry.options().credentialAlias());
        verify(repository).insert(retry);
        verify(channel).dispatch(eq(TENANT), eq(PROJECT), eq(NODE), any());
    }

    @Test
    void retryRestrictsSelectionAndRevalidatesReplacement() {
        UUID id = UUID.randomUUID();
        CollectTask original = new CollectTask(id, TENANT, PROJECT, NODE, "采集", "ssh",
                List.of("a", "b", "c"), new CollectTaskOptions("old", List.of(), List.of("system"), 7, 5),
                CollectTaskStatus.COMPLETED, 100,
                List.of(new CollectTaskFailure("a", "connect_timeout", ""),
                        new CollectTaskFailure("b", "credential_invalid", "")),
                ACTOR, null, NOW, NOW, NOW, NOW);
        when(repository.find(TENANT, PROJECT, id)).thenReturn(Optional.of(original));
        credential("new", NODE, CredentialType.SSH_KEY);
        credential("other", OTHER_NODE, CredentialType.SSH_KEY);
        credential("wrong", NODE, CredentialType.WINRM_PASSWORD);
        for (List<String> targets : List.of(List.<String>of(), List.of("a", "c"), List.of("x"), List.of("a", "a"))) {
            assertThrows(BizException.class, () -> service.retry(TENANT, PROJECT, ACTOR, id,
                    new CollectTaskService.RetryCommand(targets, "new")));
        }
        for (String alias : List.of("wrong", "other", "missing")) {
            assertThrows(BizException.class, () -> service.retry(TENANT, PROJECT, ACTOR, id,
                    new CollectTaskService.RetryCommand(List.of("a"), alias)));
        }
        verify(repository, never()).insert(any());
        CollectTask retry = service.retry(TENANT, PROJECT, ACTOR, id,
                new CollectTaskService.RetryCommand(List.of("b"), "new"));
        assertEquals(List.of("b"), retry.targets());
        assertEquals("new", retry.options().credentialAlias());
        assertEquals("old", original.options().credentialAlias());
        assertEquals(id, retry.retryOf());
        verify(channel).dispatch(eq(TENANT), eq(PROJECT), eq(NODE), any());
    }

    @Test
    void retryAgentTaskIssuesFreshInstallTokenAndRollsBackWhenDispatchFails() {
        credential("ssh-main", NODE, CredentialType.SSH_KEY);
        UUID originalId = UUID.randomUUID();
        CollectTask original = new CollectTask(originalId, TENANT, PROJECT, NODE, "Agent 批量下发", "agent",
                List.of("10.0.0.1", "10.0.0.2"),
                new CollectTaskOptions("ssh-main", List.of(), List.of("agent_install", "capabilities_probe"), 14, 50),
                CollectTaskStatus.FAILED, 100,
                List.of(new CollectTaskFailure("10.0.0.2", "connect_timeout", "timeout")),
                ACTOR, null, NOW.minusSeconds(60), NOW.minusSeconds(10), NOW.minusSeconds(50), NOW.minusSeconds(10));
        when(repository.find(TENANT, PROJECT, originalId)).thenReturn(Optional.of(original));

        CollectTask retry = service.retry(TENANT, PROJECT, ACTOR, originalId);

        assertEquals("agent", retry.method());
        assertEquals(List.of("10.0.0.2"), retry.targets());
        ArgumentCaptor<AgentInstallToken> tokenCap = ArgumentCaptor.forClass(AgentInstallToken.class);
        verify(agentTokens).insert(tokenCap.capture(), any());
        assertEquals(1, tokenCap.getValue().maxUses());
        assertEquals(NOW.plus(AgentInstallService.TOKEN_TTL), tokenCap.getValue().expiresAt());
        ArgumentCaptor<CollectTaskDispatch> sent = ArgumentCaptor.forClass(CollectTaskDispatch.class);
        verify(channel).dispatch(eq(TENANT), eq(PROJECT), eq(NODE), sent.capture());
        assertNotNull(sent.getValue().installToken());
        assertEquals(43, sent.getValue().installToken().length());
        verify(agentTokens, never()).delete(any(), any(), any());

        UUID offlineId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, offlineId)).thenReturn(Optional.of(
                new CollectTask(offlineId, TENANT, PROJECT, NODE, "Agent 批量下发", "agent", List.of("10.0.0.1"),
                        new CollectTaskOptions("ssh-main", List.of(), List.of("agent_install"), 14, 50),
                        CollectTaskStatus.FAILED, 100,
                        List.of(new CollectTaskFailure("10.0.0.1", "connect_timeout", "timeout")),
                        ACTOR, null, NOW.minusSeconds(60), NOW.minusSeconds(10), NOW.minusSeconds(50),
                        NOW.minusSeconds(10))));
        doThrow(new BizException(ErrorCode.NODE_OFFLINE, "节点离线"))
                .when(channel).dispatch(eq(TENANT), eq(PROJECT), eq(NODE), any());
        assertEquals(ErrorCode.NODE_OFFLINE, assertThrows(BizException.class,
                () -> service.retry(TENANT, PROJECT, ACTOR, offlineId)).errorCode());
        verify(agentTokens).delete(eq(TENANT), eq(PROJECT), any(UUID.class));
    }

    @Test
    void retryRejectsRunningStoppedOrNoFailureTasks() {
        UUID runningId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, runningId)).thenReturn(Optional.of(task(runningId,
                CollectTaskStatus.RUNNING, List.of())));
        assertEquals(ErrorCode.CONFLICT, assertThrows(BizException.class,
                () -> service.retry(TENANT, PROJECT, ACTOR, runningId)).errorCode());

        UUID stoppedId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, stoppedId)).thenReturn(Optional.of(task(stoppedId,
                CollectTaskStatus.STOPPED, List.of())));
        assertEquals(ErrorCode.CONFLICT, assertThrows(BizException.class,
                () -> service.retry(TENANT, PROJECT, ACTOR, stoppedId)).errorCode());

        UUID completedId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, completedId)).thenReturn(Optional.of(task(completedId,
                CollectTaskStatus.COMPLETED, List.of())));
        assertEquals(ErrorCode.CONFLICT, assertThrows(BizException.class,
                () -> service.retry(TENANT, PROJECT, ACTOR, completedId)).errorCode());

        UUID missingId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, missingId)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.retry(TENANT, PROJECT, ACTOR, missingId)).errorCode());
        verify(channel, never()).dispatch(any(), any(), any(), any());
    }

    @Test
    void cancelSendsTaskControlAndMarksCancelled() {
        UUID taskId = UUID.randomUUID();
        CollectTask running = task(taskId, CollectTaskStatus.RUNNING, List.of());
        when(repository.find(TENANT, PROJECT, taskId)).thenReturn(Optional.of(running));

        when(repository.updateRuntime(any())).thenReturn(true);
        CollectTask cancelled = service.cancel(TENANT, PROJECT, ACTOR, taskId);

        verify(channel).cancel(TENANT, PROJECT, NODE, taskId.toString());
        assertEquals(CollectTaskStatus.CANCELLED, cancelled.status());
        assertEquals(NOW, cancelled.finishedAt());
        verify(repository).updateRuntime(cancelled);
    }

    @Test
    void cancelRejectsTerminalTasksAndKeepsStateWhenNodeOffline() {
        UUID completedId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, completedId)).thenReturn(Optional.of(task(completedId,
                CollectTaskStatus.COMPLETED, List.of())));
        assertEquals(ErrorCode.CONFLICT, assertThrows(BizException.class,
                () -> service.cancel(TENANT, PROJECT, ACTOR, completedId)).errorCode());

        UUID runningId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, runningId)).thenReturn(Optional.of(task(runningId,
                CollectTaskStatus.RUNNING, List.of())));
        doThrow(new BizException(ErrorCode.NODE_OFFLINE, "节点离线"))
                .when(channel).cancel(TENANT, PROJECT, NODE, runningId.toString());
        assertEquals(ErrorCode.NODE_OFFLINE, assertThrows(BizException.class,
                () -> service.cancel(TENANT, PROJECT, ACTOR, runningId)).errorCode());
        verify(repository, never()).updateRuntime(any());
    }

    @Test
    void deleteRejectsRunningAndMissingTasks() {
        UUID runningId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, runningId))
                .thenReturn(Optional.of(task(runningId, CollectTaskStatus.RUNNING, List.of())));
        assertEquals(ErrorCode.CONFLICT, assertThrows(BizException.class,
                () -> service.delete(TENANT, PROJECT, ACTOR, runningId)).errorCode());
        verify(repository, never()).delete(any(), any(), any());

        UUID missingId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, missingId)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.delete(TENANT, PROJECT, ACTOR, missingId)).errorCode());
    }

    @Test
    void deleteTerminalTaskAndPropagatesSamplingConflict() {
        UUID failedId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, failedId))
                .thenReturn(Optional.of(task(failedId, CollectTaskStatus.FAILED, List.of())));
        when(repository.delete(TENANT, PROJECT, failedId)).thenReturn(true);
        service.delete(TENANT, PROJECT, ACTOR, failedId);
        verify(repository).delete(TENANT, PROJECT, failedId);
        verify(audit).record(eq(TENANT), eq(ACTOR), eq(PROJECT), eq(AuditActions.COLLECT_TASK_DELETE),
                eq(failedId.toString()), any());

        UUID samplingId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, samplingId))
                .thenReturn(Optional.of(task(samplingId, CollectTaskStatus.COMPLETED, List.of())));
        when(repository.delete(TENANT, PROJECT, samplingId))
                .thenThrow(new BizException(ErrorCode.CONFLICT, "任务性能采样尚未结束，请先停止采样"));
        assertEquals(ErrorCode.CONFLICT, assertThrows(BizException.class,
                () -> service.delete(TENANT, PROJECT, ACTOR, samplingId)).errorCode());

        UUID goneId = UUID.randomUUID();
        when(repository.find(TENANT, PROJECT, goneId))
                .thenReturn(Optional.of(task(goneId, CollectTaskStatus.CANCELLED, List.of())));
        when(repository.delete(TENANT, PROJECT, goneId)).thenReturn(false);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.delete(TENANT, PROJECT, ACTOR, goneId)).errorCode());
    }

    @Test
    void deleteRejectedWhenProjectArchived() {
        doThrow(new BizException(ErrorCode.PROJECT_ARCHIVED, "项目已归档")).when(projectGuard).requireWritable(PROJECT);
        assertEquals(ErrorCode.PROJECT_ARCHIVED, assertThrows(BizException.class,
                () -> service.delete(TENANT, PROJECT, ACTOR, UUID.randomUUID())).errorCode());
        verify(repository, never()).delete(any(), any(), any());
    }

    @Test
    void listAndGetDelegateToRepository() {
        CollectTask task = task(UUID.randomUUID(), CollectTaskStatus.PENDING, List.of());
        when(repository.findPage(TENANT, PROJECT, 0, 20)).thenReturn(List.of(task));
        when(repository.count(TENANT, PROJECT)).thenReturn(1L);

        PageResult<CollectTask> page = service.list(TENANT, PROJECT, PageQuery.of(1, 20, null));
        assertEquals(1, page.total());
        assertEquals(1, page.items().size());
        assertEquals(task, page.items().get(0));

        when(repository.find(TENANT, PROJECT, task.id())).thenReturn(Optional.of(task));
        assertEquals(task, service.get(TENANT, PROJECT, task.id()));
        assertNotNull(service.listRecent(TENANT, PROJECT));
    }

    private CollectTask task(UUID id, CollectTaskStatus status, List<CollectTaskFailure> failures) {
        return new CollectTask(id, TENANT, PROJECT, NODE, "任务", "ssh", List.of("10.0.0.1"),
                new CollectTaskOptions("prod-ssh", List.of(), List.of(), 7, 50), status, 50, failures, ACTOR, null,
                NOW.minusSeconds(60), NOW.minusSeconds(10), NOW.minusSeconds(50), null);
    }
}
