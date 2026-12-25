package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.discovery.domain.CollectTaskJumpHost;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.CredentialType;
import com.cma.discovery.domain.NodeTaskChannel;
import com.cma.discovery.domain.PerfSampling;
import com.cma.discovery.domain.PerfSamplingRepository;
import com.cma.discovery.domain.SamplingControlDispatch;
import com.cma.discovery.domain.SamplingLifecycle;
import com.cma.discovery.domain.SamplingSkip;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SamplingServiceTest {

    private static final Instant T0 = Instant.parse("2026-12-22T02:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();

    @Mock private PerfSamplingRepository sampling;
    @Mock private CollectTaskRepository tasks;
    @Mock private CredentialRepository credentials;
    @Mock private NodeTaskChannel channel;
    @Mock private ActiveProjectGuard projectGuard;
    @Mock private AuditService auditService;

    private MutableClock clock;
    private SamplingService service;

    static final class MutableClock extends Clock {
        private Instant now = T0;
        void set(Instant instant) { now = instant; }
        void advance(Duration duration) { now = now.plus(duration); }
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        service = new SamplingService(sampling, tasks, credentials, channel, projectGuard, auditService, clock);
        lenient().when(channel.samplingNodeOnline(any(), any(), any())).thenReturn(true);
    }

    private CollectTask task(boolean samplingEnabled, CollectTaskStatus status, List<String> targets,
                             List<CollectTaskFailure> failures) {
        CollectTaskOptions options = new CollectTaskOptions("primary",
                List.of(new CollectTaskJumpHost("gateway:22", "jump")), List.of(), 14, 50, samplingEnabled,
                Map.of("primary", "v1", "jump", "v1"));
        return new CollectTask(TASK, TENANT, PROJECT, NODE, "task", "ssh", targets, options, status, 100,
                failures, ACTOR, null, T0, T0, T0, status.terminal() ? T0 : null);
    }

    private PerfSampling job(UUID id, UUID hostId, String target, SamplingLifecycle lifecycle) {
        return new PerfSampling(id, TENANT, PROJECT, TASK, NODE, hostId, target, "ssh", lifecycle,
                null, 0, null, clock.instant());
    }

    private CredentialMetadata credential(String alias) {
        return new CredentialMetadata(TENANT, PROJECT, alias, CredentialType.SSH_KEY, NODE, false,
                T0, T0, "v1", true, "ready");
    }

    @Test
    void createsJobsForCompletedSamplingTaskAndSkipsIneligibleTargets() {
        List<String> targets = List.of("10.0.0.1", "10.0.0.2", "10.0.0.3", "10.0.0.4", "10.0.0.5");
        when(tasks.find(TENANT, PROJECT, TASK)).thenReturn(Optional.of(task(true, CollectTaskStatus.COMPLETED,
                targets, List.of(new CollectTaskFailure("10.0.0.5", "connect_timeout", "timeout")))));
        UUID host1 = UUID.randomUUID();
        UUID host2 = UUID.randomUUID();
        UUID host3 = UUID.randomUUID();
        when(sampling.findBindings(TENANT, PROJECT, TASK)).thenReturn(List.of(
                new PerfSamplingRepository.PerfSamplingBinding("10.0.0.1", host1),
                new PerfSamplingRepository.PerfSamplingBinding("10.0.0.2", host2),
                new PerfSamplingRepository.PerfSamplingBinding("10.0.0.3", host3)));
        when(sampling.findByTask(TENANT, PROJECT, TASK)).thenReturn(List.of());
        when(sampling.findActiveByHost(TENANT, PROJECT, host1)).thenReturn(Optional.empty());
        when(sampling.findActiveByHost(TENANT, PROJECT, host2)).thenReturn(Optional.of(
                job(UUID.randomUUID(), host2, "10.0.0.2", SamplingLifecycle.start(T0, 14))));
        when(sampling.findActiveByHost(TENANT, PROJECT, host3)).thenReturn(Optional.empty());
        when(sampling.hasRecentAgentMetric(eq(TENANT), eq(PROJECT), eq(host1), any())).thenReturn(false);
        when(sampling.hasRecentAgentMetric(eq(TENANT), eq(PROJECT), eq(host3), any())).thenReturn(true);

        int created = service.ensureJobsForCompletedTask(TENANT, PROJECT, TASK);

        assertEquals(1, created);
        ArgumentCaptor<PerfSampling> inserted = ArgumentCaptor.forClass(PerfSampling.class);
        verify(sampling).insert(inserted.capture());
        PerfSampling job = inserted.getValue();
        assertEquals(host1, job.hostId());
        assertEquals("10.0.0.1", job.target());
        assertEquals(SamplingLifecycle.Status.PENDING, job.lifecycle().status());
        assertEquals(1, job.lifecycle().revision());
        assertEquals(T0.plus(Duration.ofDays(14)), job.lifecycle().expiresAt());
        assertEquals(T0.plus(Duration.ofMinutes(90)), job.lifecycle().authorizedUntil());

        ArgumentCaptor<SamplingControlDispatch> dispatch = ArgumentCaptor.forClass(SamplingControlDispatch.class);
        verify(channel).startSampling(eq(TENANT), eq(PROJECT), eq(NODE), eq(TASK.toString()), dispatch.capture());
        assertEquals("start_sampling", dispatch.getValue().samplingId().equals(job.id().toString())
                ? "start_sampling" : "unexpected");
        assertEquals(Map.of("primary", "v1", "jump", "v1"), dispatch.getValue().credentialVersions());
        assertEquals(1, dispatch.getValue().jumpHosts().size());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<SamplingSkip>> skips = ArgumentCaptor.forClass(List.class);
        verify(tasks).appendSamplingSkips(eq(TENANT), eq(PROJECT), eq(TASK), skips.capture());
        assertEquals(List.of(
                new SamplingSkip("10.0.0.2", "already_sampling"),
                new SamplingSkip("10.0.0.3", "agent_takeover"),
                new SamplingSkip("10.0.0.4", "binding_missing")), skips.getValue());
        verify(auditService).record(eq(TENANT), eq(ACTOR), eq(PROJECT), eq(AuditActions.SAMPLING_START),
                eq(job.id().toString()), any());
    }

    @Test
    void stopSamplingIsIdempotentAndOnlyStopsTaskJobs() {
        when(tasks.find(TENANT, PROJECT, TASK)).thenReturn(Optional.of(
                task(true, CollectTaskStatus.COMPLETED, List.of("10.0.0.1"), List.of())));
        UUID jobId = UUID.randomUUID();
        UUID host = UUID.randomUUID();
        PerfSampling running = job(jobId, host, "10.0.0.1", SamplingLifecycle.start(T0, 14));
        when(sampling.findByTask(TENANT, PROJECT, TASK)).thenReturn(List.of(running));
        when(sampling.update(any(), eq(1L))).thenReturn(true);

        CollectTask result = service.stopSampling(TENANT, PROJECT, ACTOR, TASK);

        assertEquals(TASK, result.id());
        ArgumentCaptor<PerfSampling> updated = ArgumentCaptor.forClass(PerfSampling.class);
        verify(sampling).update(updated.capture(), eq(1L));
        assertEquals(SamplingLifecycle.Status.STOPPING, updated.getValue().lifecycle().status());
        assertEquals(2, updated.getValue().lifecycle().revision());
        assertEquals(SamplingLifecycle.StopReason.MANUAL, updated.getValue().lifecycle().stopReason());
        ArgumentCaptor<SamplingControlDispatch> dispatch = ArgumentCaptor.forClass(SamplingControlDispatch.class);
        verify(channel).stopSampling(eq(TENANT), eq(PROJECT), eq(NODE), eq(TASK.toString()), dispatch.capture());
        assertEquals("manual", dispatch.getValue().stopReason());
        verify(auditService).record(eq(TENANT), eq(ACTOR), eq(PROJECT), eq(AuditActions.SAMPLING_STOP),
                eq(TASK.toString()), any());

        // 重复停止：作业已处于 stopping，不再下发也不重复更新。
        PerfSampling stopping = updated.getValue();
        when(sampling.findByTask(TENANT, PROJECT, TASK)).thenReturn(List.of(stopping));
        service.stopSampling(TENANT, PROJECT, ACTOR, TASK);
        verify(sampling).update(any(), eq(1L));
    }

    @Test
    void applyReportHandlesRevisionIdempotencyAndRejectsFutureRevision() {
        UUID jobId = UUID.randomUUID();
        UUID host = UUID.randomUUID();
        PerfSampling stopping = job(jobId, host, "10.0.0.1",
                SamplingLifecycle.start(T0, 14).stop(SamplingLifecycle.StopReason.MANUAL));
        when(sampling.find(TENANT, PROJECT, jobId)).thenReturn(Optional.of(stopping));
        when(sampling.update(any(), eq(2L))).thenReturn(true);

        service.applyReport(TENANT, PROJECT, NODE, new SamplingService.Report(jobId.toString(), 2, "stopped",
                T0.plusSeconds(30), 0, null));

        ArgumentCaptor<PerfSampling> updated = ArgumentCaptor.forClass(PerfSampling.class);
        verify(sampling).update(updated.capture(), eq(2L));
        assertEquals(SamplingLifecycle.Status.STOPPED, updated.getValue().lifecycle().status());
        assertEquals(T0.plusSeconds(30), updated.getValue().lastSampledAt());
        verify(auditService).record(eq(TENANT), eq(NODE), eq(PROJECT), eq(AuditActions.SAMPLING_STOP),
                eq(jobId.toString()), any());

        // 超前版本拒绝。
        BizException conflict = assertThrows(BizException.class, () -> service.applyReport(TENANT, PROJECT, NODE,
                new SamplingService.Report(jobId.toString(), 3, "running", T0, 0, null)));
        assertEquals(ErrorCode.CONFLICT, conflict.errorCode());

        // 错误节点忽略。
        when(sampling.find(TENANT, PROJECT, jobId)).thenReturn(Optional.of(stopping));
        service.applyReport(TENANT, PROJECT, UUID.randomUUID(),
                new SamplingService.Report(jobId.toString(), 2, "stopped", T0, 0, null));
        verify(sampling).update(any(), eq(2L));
    }

    @Test
    void agentTakeoverStopsOnlyCurrentHostJobForFreshMetric() {
        UUID jobId = UUID.randomUUID();
        UUID host = UUID.randomUUID();
        PerfSampling running = job(jobId, host, "10.0.0.1", SamplingLifecycle.start(T0, 14));
        when(sampling.findActiveByHost(TENANT, PROJECT, host)).thenReturn(Optional.of(running));
        when(sampling.update(any(), eq(1L))).thenReturn(true);
        when(tasks.find(TENANT, PROJECT, TASK)).thenReturn(Optional.of(
                task(true, CollectTaskStatus.COMPLETED, List.of("10.0.0.1"), List.of())));

        assertFalse(service.onAgentMetric(TENANT, PROJECT, host, T0.minus(Duration.ofMinutes(10))));
        verify(sampling, never()).update(any(), anyLong());

        assertTrue(service.onAgentMetric(TENANT, PROJECT, host, T0.minusSeconds(30)));
        ArgumentCaptor<PerfSampling> updated = ArgumentCaptor.forClass(PerfSampling.class);
        verify(sampling).update(updated.capture(), eq(1L));
        assertEquals(SamplingLifecycle.Status.STOPPING, updated.getValue().lifecycle().status());
        assertEquals(SamplingLifecycle.StopReason.AGENT_TAKEOVER, updated.getValue().lifecycle().stopReason());
        verify(channel).stopSampling(eq(TENANT), eq(PROJECT), eq(NODE), eq(TASK.toString()), any());
        verify(auditService).record(eq(TENANT), eq(NODE), eq(PROJECT), eq(AuditActions.SAMPLING_TAKEOVER),
                eq(jobId.toString()), any());
    }

    @Test
    void reconcileRenewsAfterThirtyMinutesWithoutExtendingExpiry() {
        UUID jobId = UUID.randomUUID();
        UUID host = UUID.randomUUID();
        SamplingLifecycle start = SamplingLifecycle.start(T0, 14);
        PerfSampling running = job(jobId, host, "10.0.0.1", start);
        when(sampling.findAllActive(TENANT)).thenReturn(List.of(running));
        when(tasks.find(TENANT, PROJECT, TASK)).thenReturn(Optional.of(
                task(true, CollectTaskStatus.COMPLETED, List.of("10.0.0.1"), List.of())));
        when(projectGuard.isWritable(PROJECT)).thenReturn(true);
        when(credentials.find(TENANT, PROJECT, "primary")).thenReturn(Optional.of(credential("primary")));
        when(credentials.find(TENANT, PROJECT, "jump")).thenReturn(Optional.of(credential("jump")));
        when(sampling.hostExists(TENANT, PROJECT, host)).thenReturn(true);
        when(sampling.update(any(), eq(1L))).thenReturn(true);

        clock.advance(Duration.ofMinutes(31));
        int changed = service.reconcileTenant(TENANT);

        assertEquals(1, changed);
        ArgumentCaptor<PerfSampling> updated = ArgumentCaptor.forClass(PerfSampling.class);
        verify(sampling).update(updated.capture(), eq(1L));
        SamplingLifecycle next = updated.getValue().lifecycle();
        assertEquals(2, next.revision());
        assertEquals(clock.instant(), next.issuedAt());
        assertEquals(clock.instant().plus(Duration.ofMinutes(90)), next.authorizedUntil());
        assertEquals(start.expiresAt(), next.expiresAt());
        verify(auditService).record(eq(TENANT), eq(ACTOR), eq(PROJECT), eq(AuditActions.SAMPLING_RENEW),
                eq(jobId.toString()), any());
        verify(channel).startSampling(eq(TENANT), eq(PROJECT), eq(NODE), eq(TASK.toString()), any());

        // 到期：进入 completed，不再续期/下发。
        clock.set(start.expiresAt());
        PerfSampling expired = updated.getValue();
        when(sampling.findAllActive(TENANT)).thenReturn(List.of(expired));
        when(sampling.update(any(), eq(2L))).thenReturn(true);
        service.reconcileTenant(TENANT);
        ArgumentCaptor<PerfSampling> completed = ArgumentCaptor.forClass(PerfSampling.class);
        verify(sampling).update(completed.capture(), eq(2L));
        assertEquals(SamplingLifecycle.Status.COMPLETED, completed.getValue().lifecycle().status());
    }

    @Test
    void reconnectAfterGrantExpiryRequiresFreshAuthorization() {
        UUID host = UUID.randomUUID();
        clock.advance(Duration.ofMinutes(95));
        var expired = SamplingLifecycle.start(T0, 14).at(clock.instant());
        var job = job(UUID.randomUUID(), host, "10.0.0.1", expired);
        when(sampling.findAllActive(TENANT)).thenReturn(List.of(job));
        when(tasks.find(TENANT, PROJECT, TASK)).thenReturn(Optional.of(
                task(true, CollectTaskStatus.COMPLETED, List.of("10.0.0.1"), List.of())));
        when(projectGuard.isWritable(PROJECT)).thenReturn(true);
        when(credentials.find(TENANT, PROJECT, "primary")).thenReturn(Optional.of(credential("primary")));
        when(credentials.find(TENANT, PROJECT, "jump")).thenReturn(Optional.empty(), Optional.of(credential("jump")));
        when(sampling.hostExists(TENANT, PROJECT, host)).thenReturn(true);
        when(sampling.update(any(), eq(1L))).thenReturn(true);
        service.reconcileTenant(TENANT);
        verify(channel, never()).startSampling(any(), any(), any(), anyString(), any());
        service.reconcileTenant(TENANT);
        var changed = ArgumentCaptor.forClass(PerfSampling.class);
        verify(sampling).update(changed.capture(), eq(1L));
        var grant = changed.getValue().lifecycle();
        assertEquals(2, grant.revision());
        assertEquals(clock.instant().plus(Duration.ofMinutes(90)), grant.authorizedUntil());
        assertEquals(expired.expiresAt(), grant.expiresAt());
        verify(channel).startSampling(eq(TENANT), eq(PROJECT), eq(NODE), eq(TASK.toString()), any());
    }

    @Test
    void reconcileDegradesWhenAuthorizationExpiresWithoutRenewal() {
        UUID jobId = UUID.randomUUID();
        UUID host = UUID.randomUUID();
        PerfSampling running = job(jobId, host, "10.0.0.1", SamplingLifecycle.start(T0, 14));
        when(sampling.findAllActive(TENANT)).thenReturn(List.of(running));
        when(tasks.find(TENANT, PROJECT, TASK)).thenReturn(Optional.of(
                task(true, CollectTaskStatus.COMPLETED, List.of("10.0.0.1"), List.of())));
        when(sampling.update(any(), eq(1L))).thenReturn(true);

        clock.advance(Duration.ofMinutes(90));
        service.reconcileTenant(TENANT);

        ArgumentCaptor<PerfSampling> updated = ArgumentCaptor.forClass(PerfSampling.class);
        verify(sampling).update(updated.capture(), eq(1L));
        assertEquals(SamplingLifecycle.Status.DEGRADED, updated.getValue().lifecycle().status());
        verify(channel, never()).startSampling(any(), any(), any(), anyString(), any());
    }

    @Test
    void archivedProjectStopsSamplingJobsAndNotifiesNode() {
        UUID jobId = UUID.randomUUID();
        UUID host = UUID.randomUUID();
        PerfSampling running = job(jobId, host, "10.0.0.1", SamplingLifecycle.start(T0, 14));
        when(sampling.findAllActive(TENANT)).thenReturn(List.of(running));
        when(sampling.update(any(), eq(1L))).thenReturn(true);
        when(tasks.find(TENANT, PROJECT, TASK)).thenReturn(Optional.of(
                task(true, CollectTaskStatus.COMPLETED, List.of("10.0.0.1"), List.of())));

        int stopped = service.stopForArchivedProject(TENANT, PROJECT);

        assertEquals(1, stopped);
        ArgumentCaptor<PerfSampling> updated = ArgumentCaptor.forClass(PerfSampling.class);
        verify(sampling).update(updated.capture(), eq(1L));
        assertEquals(SamplingLifecycle.Status.STOPPING, updated.getValue().lifecycle().status());
        assertEquals(SamplingLifecycle.StopReason.PROJECT_ARCHIVED, updated.getValue().lifecycle().stopReason());
        verify(channel).stopSampling(eq(TENANT), eq(PROJECT), eq(NODE), eq(TASK.toString()), any());
        verify(auditService).record(eq(PROJECT), eq(AuditActions.SAMPLING_STOP), eq(PROJECT.toString()), any());
    }
}
