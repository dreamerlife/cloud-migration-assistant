package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.ConnectionReport;
import com.cma.discovery.domain.HostReport;
import com.cma.discovery.domain.HostReportRepository;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.TaskEventReport;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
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

    private CollectTaskReportService service;

    @BeforeEach
    void setUp() {
        service = new CollectTaskReportService(tasks, hosts, detection, projectGuard, credentials,
                new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private CollectTask task(CollectTaskStatus status) {
        return new CollectTask(TASK_ID, TENANT, PROJECT, NODE, "任务", "ssh", List.of("10.0.0.1"),
                new CollectTaskOptions("prod-ssh", List.of(), List.of(), 7, 50), status, 0, List.of(), ACTOR, null,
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
        verify(credentials, never()).releaseAfterTask(any(), any(), any(), any());
    }

    @Test
    void terminalEventPersistsFailuresReleasesCredentialAndTruncatesLongFields() {
        when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(task(CollectTaskStatus.RUNNING)));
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
        verify(credentials).releaseAfterTask(TENANT, PROJECT, ACTOR, "prod-ssh");
    }

    @Test
    void autoDeleteFailureDoesNotBreakTerminalUpdate() {
        when(tasks.find(TENANT, PROJECT, TASK_ID)).thenReturn(Optional.of(task(CollectTaskStatus.RUNNING)));
        when(credentials.releaseAfterTask(TENANT, PROJECT, ACTOR, "prod-ssh"))
                .thenThrow(new BizException(ErrorCode.NODE_OFFLINE, "节点离线"));

        service.applyTaskEvent(TENANT, PROJECT, NODE, new TaskEventReport(TASK_ID.toString(), "cancelled", -5,
                List.of()));

        ArgumentCaptor<CollectTask> updated = ArgumentCaptor.forClass(CollectTask.class);
        verify(tasks).updateRuntime(updated.capture());
        assertEquals(CollectTaskStatus.CANCELLED, updated.getValue().status());
        assertEquals(0, updated.getValue().percent(), "进度下限 0");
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
