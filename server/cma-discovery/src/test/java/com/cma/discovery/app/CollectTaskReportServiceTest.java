package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.ConnectionReport;
import com.cma.discovery.domain.HostReport;
import com.cma.discovery.domain.HostReportRepository;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.TaskEventReport;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T2-07 节点上报落库：TaskEvent 状态/进度/失败与凭据自动删除、HostBatch 与 ConnectionBatch 基础落库、归档拒绝 */
@ExtendWith(MockitoExtension.class)
class CollectTaskReportServiceTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final UUID TASK_ID = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();
    private static final UUID HOST_ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");

    @Mock
    private CollectTaskRepository tasks;
    @Mock
    private HostReportRepository hosts;
    @Mock
    private MiddlewareDetectionService detection;
    @Mock
    private ActiveProjectGuard projectGuard;
    @Mock
    private CredentialService credentials;
    @Mock
    private CredentialReleaseExecutor releaseExecutor;

    private CollectTaskReportService service;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(tasks.updateRuntime(any())).thenReturn(true);
        service = new CollectTaskReportService(tasks, hosts, detection, projectGuard, credentials, releaseExecutor,
                new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void runReleaseInline() {
        doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        }).when(releaseExecutor).execute(any(Runnable.class));
    }

    private CollectTask task(CollectTaskStatus status) {
        return new CollectTask(TASK_ID, TENANT, PROJECT, NODE, "任务", "ssh", List.of("10.0.0.1"),
                new CollectTaskOptions("prod-ssh", List.of(), List.of(), 7, 50, false,
                        java.util.Map.of("prod-ssh", "v1")), status, 0, List.of(), ACTOR, null,
                NOW.minusSeconds(30), NOW.minusSeconds(30), null, null);
    }

    @Test
    void runningEventUpdatesStatusProgressAndStartedAtWithoutReleasingCredential() {
        when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(task(CollectTaskStatus.PENDING)));

        service.applyTaskEvent(TENANT, PROJECT, NODE, new TaskEventReport(TASK_ID.toString(), "running", 40,
                List.of()));

        ArgumentCaptor<CollectTask> updated = ArgumentCaptor.forClass(CollectTask.class);
        verify(tasks).updateRuntime(updated.capture());
        assertEquals(CollectTaskStatus.RUNNING, updated.getValue().status());
        assertEquals(40, updated.getValue().percent());
        assertEquals(NOW, updated.getValue().startedAt());
        assertNull(updated.getValue().finishedAt());
        assertTrue(updated.getValue().failures().isEmpty());
        verify(credentials, never()).releaseAfterTask(any(), any(), any(), any(), any());
    }

    @Test
    void completedEventPersistsFailuresReleasesCredentialAndTruncatesLongFields() {
        when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(task(CollectTaskStatus.RUNNING)));
        when(credentials.releaseAfterTask(TENANT, PROJECT, ACTOR, "prod-ssh", "v1")).thenAnswer(invocation -> {
            assertEquals(TENANT.toString(), TenantContext.tenantId(), "清理任务需在节点租户上下文中执行");
            return true;
        });
        runReleaseInline();
        String longDetail = "x".repeat(1200);

        service.applyTaskEvent(TENANT, PROJECT, NODE, new TaskEventReport(TASK_ID.toString(), "completed", 150,
                List.of(new CollectTaskFailure("10.0.0.2", "credential_invalid", longDetail))));

        ArgumentCaptor<CollectTask> updated = ArgumentCaptor.forClass(CollectTask.class);
        verify(tasks).updateRuntime(updated.capture());
        assertEquals(CollectTaskStatus.COMPLETED, updated.getValue().status());
        assertEquals(100, updated.getValue().percent(), "进度上限 100");
        assertEquals(NOW, updated.getValue().finishedAt());
        assertEquals(1, updated.getValue().failures().size());
        assertEquals(1000, updated.getValue().failures().get(0).detail().length());
        verify(releaseExecutor).execute(any(Runnable.class));
        verify(credentials).releaseAfterTask(TENANT, PROJECT, ACTOR, "prod-ssh", "v1");
        assertNull(TenantContext.tenantId(), "清理任务结束后应恢复调用线程的租户上下文");
    }

    @Test
    void staleCompletionAndHistoricalOrSamplingTasksCannotScheduleDeletion() {
        var event = new TaskEventReport(TASK_ID.toString(), "completed", 100, List.of());
        var running = task(CollectTaskStatus.RUNNING);
        when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(running));
        when(tasks.updateRuntime(any())).thenReturn(false, true, true);
        service.applyTaskEvent(TENANT, PROJECT, NODE, event);
        for (boolean enabled : List.of(false, true)) {
            var options = new CollectTaskOptions("prod-ssh", List.of(), List.of(), 14, 50, enabled,
                    enabled ? java.util.Map.of("prod-ssh", "v1") : java.util.Map.of());
            var stored = new CollectTask(TASK_ID, TENANT, PROJECT, NODE, "sample", "ssh", List.of("host"),
                    options, CollectTaskStatus.RUNNING, 50, List.of(), ACTOR, null, NOW, NOW, NOW, null);
            when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(stored));
            service.applyTaskEvent(TENANT, PROJECT, NODE, event);
        }
        verify(releaseExecutor, never()).execute(any(Runnable.class));
    }

    @Test
    void failedOrCancelledEventKeepsCredential() {
        when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(task(CollectTaskStatus.RUNNING)));

        service.applyTaskEvent(TENANT, PROJECT, NODE, new TaskEventReport(TASK_ID.toString(), "failed", 100,
                List.of(new CollectTaskFailure("10.0.0.1", "network_unreachable", "unreachable"))));
        service.applyTaskEvent(TENANT, PROJECT, NODE, new TaskEventReport(TASK_ID.toString(), "cancelled", 30,
                List.of()));

        verify(tasks, times(2)).updateRuntime(any(CollectTask.class));
        verify(releaseExecutor, never()).execute(any(Runnable.class));
        verify(credentials, never()).releaseAfterTask(any(), any(), any(), any(), any());
    }

    @Test
    void completedEventSchedulesReleaseOnlyAfterTransactionCommit() {
        when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(task(CollectTaskStatus.RUNNING)));
        List<Runnable> submitted = new ArrayList<>();
        doAnswer(invocation -> {
            submitted.add(invocation.getArgument(0));
            return null;
        }).when(releaseExecutor).execute(any(Runnable.class));
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.applyTaskEvent(TENANT, PROJECT, NODE, new TaskEventReport(TASK_ID.toString(), "completed", 100,
                    List.of()));

            verify(credentials, never()).releaseAfterTask(any(), any(), any(), any(), any());
            assertTrue(submitted.isEmpty(), "任务成功状态提交前不得投递凭据删除");

            for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCommit();
            }
            assertEquals(1, submitted.size(), "事务提交后应投递一次凭据删除");
            submitted.get(0).run();
            verify(credentials).releaseAfterTask(TENANT, PROJECT, ACTOR, "prod-ssh", "v1");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void completedEventDoesNotBlockReportThreadOnSlowCredentialRelease() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            CredentialReleaseExecutor asyncExecutor = new CredentialReleaseExecutor(pool);
            CollectTaskReportService asyncService = new CollectTaskReportService(tasks, hosts, detection,
                    projectGuard, credentials, asyncExecutor, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
            when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(task(CollectTaskStatus.RUNNING)));
            when(credentials.releaseAfterTask(TENANT, PROJECT, ACTOR, "prod-ssh", "v1")).thenAnswer(invocation -> {
                entered.countDown();
                assertTrue(release.await(2, TimeUnit.SECONDS));
                return true;
            });

            asyncService.applyTaskEvent(TENANT, PROJECT, NODE,
                    new TaskEventReport(TASK_ID.toString(), "completed", 100, List.of()));

            assertTrue(entered.await(2, TimeUnit.SECONDS), "凭据删除应在独立线程执行");
            verify(tasks).updateRuntime(any(CollectTask.class));
            release.countDown();
            verify(credentials, timeout(2000)).releaseAfterTask(TENANT, PROJECT, ACTOR, "prod-ssh", "v1");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void autoDeleteFailureDoesNotBreakCompletedUpdate() {
        when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(task(CollectTaskStatus.RUNNING)));
        when(credentials.releaseAfterTask(TENANT, PROJECT, ACTOR, "prod-ssh", "v1"))
                .thenThrow(new BizException(ErrorCode.NODE_OFFLINE, "节点离线"));
        runReleaseInline();

        service.applyTaskEvent(TENANT, PROJECT, NODE, new TaskEventReport(TASK_ID.toString(), "completed", -5,
                List.of()));

        ArgumentCaptor<CollectTask> updated = ArgumentCaptor.forClass(CollectTask.class);
        verify(tasks).updateRuntime(updated.capture());
        assertEquals(CollectTaskStatus.COMPLETED, updated.getValue().status());
        assertEquals(0, updated.getValue().percent(), "进度下限 0");
        verify(credentials).releaseAfterTask(TENANT, PROJECT, ACTOR, "prod-ssh", "v1");
    }

    @Test
    void rejectsUnknownStatusAndIgnoresUnknownTaskOrOtherNode() {
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.applyTaskEvent(TENANT, PROJECT, NODE,
                        new TaskEventReport(TASK_ID.toString(), "succeeded", 0, List.of()))).errorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.applyTaskEvent(TENANT, PROJECT, NODE,
                        new TaskEventReport(TASK_ID.toString(), "pending", 0, List.of()))).errorCode());

        service.applyTaskEvent(TENANT, PROJECT, NODE, new TaskEventReport("not-a-uuid", "running", 0, List.of()));
        when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.empty());
        service.applyTaskEvent(TENANT, PROJECT, NODE, new TaskEventReport(TASK_ID.toString(), "running", 0,
                List.of()));
        when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(task(CollectTaskStatus.RUNNING)));
        service.applyTaskEvent(TENANT, PROJECT, UUID.randomUUID(),
                new TaskEventReport(TASK_ID.toString(), "completed", 100, List.of()));
        verify(tasks, never()).updateRuntime(any());
    }

    @Test
    void hostBatchSavesValidReportsAndSkipsInvalidPayloadOrUnknownSource() {
        Instant at = NOW.minusSeconds(5);
        when(hosts.saveHost(TENANT, PROJECT, "10.0.0.5", "db-01", HostSource.SSH, "{\"schema_version\":1}", at))
                .thenReturn(HOST_ID);
        service.applyHostBatch(TENANT, PROJECT, NODE, TASK_ID.toString(), List.of(
                new HostReport("10.0.0.5", "db-01", "ssh", "{\"schema_version\":1}", at),
                new HostReport("10.0.0.6", "db-02", "ssh", "not-json", at),
                new HostReport("10.0.0.7", "db-03", "bogus", "{\"schema_version\":1}", at),
                new HostReport(" ", " ", "ssh", "{}", at)));

        verify(hosts).saveHost(TENANT, PROJECT, "10.0.0.5", "db-01", HostSource.SSH, "{\"schema_version\":1}", at);
        verify(hosts, never()).saveHost(eq(TENANT), eq(PROJECT), eq("10.0.0.6"), any(), any(), any(), any());
        verify(hosts, never()).saveHost(eq(TENANT), eq(PROJECT), eq("10.0.0.7"), any(), any(), any(), any());
        verify(hosts, never()).saveHost(eq(TENANT), eq(PROJECT), eq(" "), any(), any(), any(), any());
        verify(detection).recompute(TENANT, PROJECT, HOST_ID);
    }

    @Test
    void hostBatchDefaultsBlankPayloadAndCollectedAt() {
        when(hosts.saveHost(TENANT, PROJECT, "10.0.0.5", null, HostSource.AGENT, "{}", NOW)).thenReturn(HOST_ID);

        service.applyHostBatch(TENANT, PROJECT, NODE, TASK_ID.toString(),
                List.of(new HostReport("10.0.0.5", null, "AGENT", " ", null)));

        verify(hosts).saveHost(TENANT, PROJECT, "10.0.0.5", null, HostSource.AGENT, "{}", NOW);
        verify(detection).recompute(TENANT, PROJECT, HOST_ID);
    }

    @Test
    void cloudBatchReconcilesStaleHostsAndResourcesBeforeSaving() {
        CloudSyncService cloudSync = mock(CloudSyncService.class);
        service.setCloudSyncService(cloudSync);
        String payload = "{\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-1\"},"
                + "\"cloud_resources\":{\"disks\":[],\"vpcs\":[{\"id\":\"vpc-1\"}]}}";
        when(cloudSync.ingestFromHostPayload(TENANT, PROJECT, payload, NOW)).thenReturn(Optional.of(
                new CloudSyncService.CloudPayload("aliyun", "cn-hangzhou", "i-1", false, true,
                        Map.of("disk", Set.of(), "vpc", Set.of("vpc-1")), Set.of())));
        UUID staleId = UUID.randomUUID();
        UUID duplicateId = UUID.randomUUID();
        UUID currentId = UUID.randomUUID();
        UUID mixedId = UUID.randomUUID();
        UUID otherScopeId = UUID.randomUUID();
        when(hosts.findCloudHosts(TENANT, PROJECT, "aliyun", "cn-hangzhou")).thenReturn(List.of(
                new HostReportRepository.CloudHostRecord(staleId, "10.0.0.5", "i-old"),
                new HostReportRepository.CloudHostRecord(duplicateId, "10.0.0.8", "i-1"),
                new HostReportRepository.CloudHostRecord(currentId, "10.0.0.9", "i-1"),
                new HostReportRepository.CloudHostRecord(mixedId, "10.0.0.7", "i-old"),
                new HostReportRepository.CloudHostRecord(otherScopeId, "10.0.0.6", "i-old")));
        when(hosts.hasCloudPresenceOutsideScope(eq(TENANT), eq(PROJECT), any(), eq("aliyun"), eq("cn-hangzhou")))
                .thenAnswer(invocation -> otherScopeId.equals(invocation.getArgument(2)));
        when(hosts.saveHost(TENANT, PROJECT, "10.0.0.9", "ecs-1", HostSource.CLOUD_API, payload, NOW))
                .thenReturn(HOST_ID);

        service.applyHostBatch(TENANT, PROJECT, NODE, TASK_ID.toString(),
                List.of(new HostReport("10.0.0.9", "ecs-1", "cloud_api", payload, NOW)));

        verify(hosts).deleteHost(TENANT, PROJECT, staleId);
        verify(hosts).deleteHost(TENANT, PROJECT, duplicateId);
        verify(hosts).deleteHost(TENANT, PROJECT, mixedId);
        verify(hosts, never()).deleteHost(TENANT, PROJECT, currentId);
        verify(hosts, never()).deleteHost(TENANT, PROJECT, otherScopeId);
        verify(cloudSync, never()).deleteStaleResources(TENANT, PROJECT, "aliyun", "cn-hangzhou", "disk", Set.of());
        verify(cloudSync).deleteStaleResources(TENANT, PROJECT, "aliyun", "cn-hangzhou", "vpc", Set.of("vpc-1"));
        verify(hosts).saveHost(TENANT, PROJECT, "10.0.0.9", "ecs-1", HostSource.CLOUD_API, payload, NOW);
        verify(detection).recompute(TENANT, PROJECT, HOST_ID);
    }

    @Test
    void cloudBatchDeletesHostsWithUserDataAndAuditsCleanup() {
        CloudSyncService cloudSync = mock(CloudSyncService.class);
        AuditService audit = mock(AuditService.class);
        service.setCloudSyncService(cloudSync);
        service.setAuditService(audit);
        String payload = "{\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-1\"},"
                + "\"cloud_resources\":{\"disks\":[{\"id\":\"d-1\",\"name\":\"sys\"}]}}";
        when(cloudSync.ingestFromHostPayload(TENANT, PROJECT, payload, NOW)).thenReturn(Optional.of(
                new CloudSyncService.CloudPayload("aliyun", "cn-hangzhou", "i-1", false, true,
                        Map.of("disk", Set.of("d-1")), Set.of())));
        UUID protectedId = UUID.randomUUID();
        UUID staleId = UUID.randomUUID();
        when(hosts.findCloudHosts(TENANT, PROJECT, "aliyun", "cn-hangzhou")).thenReturn(List.of(
                new HostReportRepository.CloudHostRecord(protectedId, "10.0.0.5", "i-old"),
                new HostReportRepository.CloudHostRecord(staleId, "10.0.0.6", "i-stale")));
        when(cloudSync.deleteStaleResources(TENANT, PROJECT, "aliyun", "cn-hangzhou", "disk", Set.of("d-1")))
                .thenReturn(2);

        service.applyHostBatch(TENANT, PROJECT, NODE, TASK_ID.toString(),
                List.of(new HostReport("10.0.0.9", "ecs-1", "cloud_api", payload, NOW)));

        verify(hosts).deleteHost(TENANT, PROJECT, protectedId);
        verify(hosts).deleteHost(TENANT, PROJECT, staleId);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(audit).record(eq(TENANT), eq(NODE), eq(PROJECT), eq(AuditActions.CLOUD_SYNC_RECONCILE),
                eq("aliyun:cn-hangzhou"), detail.capture());
        assertEquals(2, detail.getValue().get("deletedHosts"));
        assertTrue(!detail.getValue().containsKey("retainedHosts"));
        assertEquals(Map.of("disk", 2), detail.getValue().get("deletedResources"));
    }

    @Test
    void agentReportSuppressedByRepositoryTombstoneSkipsDetectionAndSamplingBinding() {
        when(hosts.saveHost(TENANT, PROJECT, "10.0.0.5", "agent-host", HostSource.AGENT, "{}", NOW))
                .thenReturn(null);

        service.applyHostBatch(TENANT, PROJECT, NODE, TASK_ID.toString(),
                List.of(new HostReport("10.0.0.5", "agent-host", "agent", "{}", NOW)));

        verify(hosts).saveHost(TENANT, PROJECT, "10.0.0.5", "agent-host", HostSource.AGENT, "{}", NOW);
        verify(detection, never()).recompute(any(), any(), any());
    }

    @Test
    void cloudBatchSkipsCleanupForEmptySnapshot() {
        CloudSyncService cloudSync = mock(CloudSyncService.class);
        service.setCloudSyncService(cloudSync);
        String payload = "{\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"summary\":true},"
                + "\"cloud_resources\":{\"disks\":[],\"vpcs\":[]}}";
        when(cloudSync.ingestFromHostPayload(TENANT, PROJECT, payload, NOW)).thenReturn(Optional.of(
                new CloudSyncService.CloudPayload("aliyun", "cn-hangzhou", null, true, true,
                        Map.of("disk", Set.of(), "vpc", Set.of()), Set.of())));

        service.applyHostBatch(TENANT, PROJECT, NODE, TASK_ID.toString(),
                List.of(new HostReport("", "aliyun-cn-hangzhou-summary", "cloud_api", payload, NOW)));

        verify(hosts, never()).findCloudHosts(any(), any(), any(), any());
        verify(hosts, never()).deleteHost(any(), any(), any());
        verify(cloudSync, never()).deleteStaleResources(any(), any(), any(), any(), any(), any());
        verify(hosts, never()).saveHost(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void cloudBatchSkipsCleanupForFailedInstanceOrResourceKinds() {
        CloudSyncService cloudSync = mock(CloudSyncService.class);
        service.setCloudSyncService(cloudSync);
        String payload = "{\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"summary\":true,"
                + "\"errors\":{\"instance\":\"timeout\",\"disk\":\"denied\"}},"
                + "\"cloud_resources\":{\"disks\":[],\"vpcs\":[{\"id\":\"vpc-1\"}]}}";
        when(cloudSync.ingestFromHostPayload(TENANT, PROJECT, payload, NOW)).thenReturn(Optional.of(
                new CloudSyncService.CloudPayload("aliyun", "cn-hangzhou", null, true, true,
                        Map.of("disk", Set.of(), "vpc", Set.of("vpc-1")), Set.of("instance", "disk"))));

        service.applyHostBatch(TENANT, PROJECT, NODE, TASK_ID.toString(),
                List.of(new HostReport("", "aliyun-cn-hangzhou-summary", "cloud_api", payload, NOW)));

        verify(hosts, never()).findCloudHosts(any(), any(), any(), any());
        verify(hosts, never()).deleteHost(any(), any(), any());
        verify(cloudSync, never()).deleteStaleResources(TENANT, PROJECT, "aliyun", "cn-hangzhou", "disk", Set.of());
        verify(cloudSync).deleteStaleResources(TENANT, PROJECT, "aliyun", "cn-hangzhou", "vpc", Set.of("vpc-1"));
        verify(hosts, never()).saveHost(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void connectionBatchSavesValidConnectionsAndSkipsInvalidIps() {
        Instant first = NOW.minusSeconds(60);
        service.applyConnectionBatch(TENANT, PROJECT, NODE, List.of(
                new ConnectionReport("10.0.0.5", "10.0.0.9", 3306, "java", first, NOW, 3,
                        "udp", List.of("java", "-jar", "app.jar")),
                new ConnectionReport("not-ip", "10.0.0.9", 3306, "java", first, NOW, 3),
                new ConnectionReport("10.0.0.5", "not-ip", 3306, "java", first, NOW, 3)));

        verify(hosts).saveConnection(TENANT, PROJECT, "10.0.0.5", "10.0.0.9", 3306, "java", first, NOW, 3,
                "udp", List.of("java", "-jar", "app.jar"));
        verify(hosts, never()).saveConnection(eq(TENANT), eq(PROJECT), eq("not-ip"), any(), anyInt(), any(), any(),
                any(), anyLong(), any(), any());
        verify(hosts, never()).saveConnection(eq(TENANT), eq(PROJECT), eq("10.0.0.5"), eq("not-ip"), anyInt(), any(),
                any(), any(), anyLong(), any(), any());
    }

    @Test
    void archivedProjectRejectsAllReportWrites() {
        doThrow(new BizException(ErrorCode.PROJECT_ARCHIVED)).when(projectGuard).requireWritable(PROJECT);

        assertEquals(ErrorCode.PROJECT_ARCHIVED, assertThrows(BizException.class,
                () -> service.applyTaskEvent(TENANT, PROJECT, NODE,
                        new TaskEventReport(TASK_ID.toString(), "running", 1, List.of()))).errorCode());
        assertEquals(ErrorCode.PROJECT_ARCHIVED, assertThrows(BizException.class,
                () -> service.applyHostBatch(TENANT, PROJECT, NODE, TASK_ID.toString(),
                        List.of(new HostReport("10.0.0.5", "h", "ssh", "{}", NOW)))).errorCode());
        assertEquals(ErrorCode.PROJECT_ARCHIVED, assertThrows(BizException.class,
                () -> service.applyConnectionBatch(TENANT, PROJECT, NODE,
                        List.of(new ConnectionReport("10.0.0.5", "10.0.0.9", 3306, "java", NOW, NOW, 1))))
                .errorCode());
        verify(tasks, never()).updateRuntime(any());
        verify(hosts, never()).saveHost(any(), any(), any(), any(), any(), any(), any());
        verify(hosts, never()).saveConnection(any(), any(), any(), any(), anyInt(), any(), any(), any(), anyLong(),
                any(), any());
        verify(detection, never()).recompute(any(), any(), any());
    }
}
