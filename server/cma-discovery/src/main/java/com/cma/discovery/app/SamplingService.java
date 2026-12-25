package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.common.Ids;
import com.cma.common.TenantContext;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.NodeTaskChannel;
import com.cma.discovery.domain.PerfSampling;
import com.cma.discovery.domain.PerfSamplingRepository;
import com.cma.discovery.domain.SamplingControlDispatch;
import com.cma.discovery.domain.SamplingLifecycle;
import com.cma.discovery.domain.SamplingSkip;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 无代理持续采样控制台侧用例（A-04）：
 * 配置任务完成后按目标绑定创建逐主机作业并下发 start_sampling；停止、归档撤销、Agent 接管；
 * 处理节点 SamplingReport；在线复核续期（30 分钟）；到期与授权耗尽状态推进；回执/指令失败重试。
 */
@Service
public class SamplingService {

    private static final Logger log = LoggerFactory.getLogger(SamplingService.class);
    private static final Duration AGENT_RECENT = Duration.ofMinutes(5);
    private static final Duration AGENT_CURRENT_WINDOW_BACK = Duration.ofMinutes(2);
    private static final Duration AGENT_CURRENT_WINDOW_FORWARD = Duration.ofMinutes(1);

    private final PerfSamplingRepository sampling;
    private final CollectTaskRepository tasks;
    private final CredentialRepository credentials;
    private final NodeTaskChannel channel;
    private final ActiveProjectGuard projectGuard;
    private final AuditService auditService;
    private final Clock clock;
    /** 已成功投递的指令版本（jobId -> revision）；控制台重启后为空，重连/重启会补发当前版本。 */
    private final Map<UUID, Long> delivered = new ConcurrentHashMap<>();

    public SamplingService(PerfSamplingRepository sampling, CollectTaskRepository tasks,
                           CredentialRepository credentials, NodeTaskChannel channel,
                           ActiveProjectGuard projectGuard, AuditService auditService, Clock clock) {
        this.sampling = sampling;
        this.tasks = tasks;
        this.credentials = credentials;
        this.channel = channel;
        this.projectGuard = projectGuard;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * 配置任务完成（或完成后 HostBatch 乱序到达）时幂等核对：为成功且已绑定主机创建采样作业。
     * 排除失败目标、已有活动作业主机与近期有效 Agent 指标主机；缺少绑定/跳过写入 sampling_skips。
     */
    public int ensureJobsForCompletedTask(UUID tenantId, UUID projectId, UUID taskId) {
        CollectTask task = tasks.find(tenantId, projectId, taskId).orElse(null);
        if (task == null || !task.options().samplingEnabled() || task.status() != CollectTaskStatus.COMPLETED
                || (!"ssh".equals(task.method()) && !"winrm".equals(task.method()))) {
            return 0;
        }
        Instant now = clock.instant();
        Set<String> failed = new HashSet<>();
        task.failures().forEach(failure -> failed.add(failure.target()));
        List<PerfSamplingRepository.PerfSamplingBinding> bindings = sampling.findBindings(tenantId, projectId, taskId);
        Map<String, UUID> bindingByTarget = new LinkedHashMap<>();
        for (var binding : bindings) {
            bindingByTarget.put(binding.target(), binding.hostId());
        }
        List<PerfSampling> existingJobs = sampling.findByTask(tenantId, projectId, taskId);
        Set<UUID> existingHosts = new HashSet<>();
        for (PerfSampling existing : existingJobs) {
            existingHosts.add(existing.hostId());
        }
        List<SamplingSkip> skips = new ArrayList<>();
        int created = 0;
        for (String target : task.targets()) {
            if (failed.contains(target)) {
                continue;
            }
            UUID hostId = bindingByTarget.get(target);
            if (hostId == null) {
                skips.add(new SamplingSkip(target, "binding_missing"));
                continue;
            }
            if (existingHosts.contains(hostId)) {
                continue;
            }
            if (sampling.findActiveByHost(tenantId, projectId, hostId).isPresent()) {
                skips.add(new SamplingSkip(target, "already_sampling"));
                continue;
            }
            if (sampling.hasRecentAgentMetric(tenantId, projectId, hostId, now.minus(AGENT_RECENT))) {
                skips.add(new SamplingSkip(target, "agent_takeover"));
                continue;
            }
            SamplingLifecycle lifecycle = SamplingLifecycle.start(now, task.options().perfDays());
            PerfSampling job = new PerfSampling(Ids.uuidv7(), tenantId, projectId, taskId, task.nodeId(), hostId,
                    target, task.method(), lifecycle, null, 0, null, now);
            try {
                sampling.insert(job);
            } catch (DuplicateKeyException duplicate) {
                skips.add(new SamplingSkip(target, "already_sampling"));
                continue;
            }
            existingHosts.add(hostId);
            created++;
            audit(tenantId, task.createdBy(), projectId, AuditActions.SAMPLING_START, job.id().toString(),
                    Map.of("taskId", taskId.toString(), "hostId", hostId.toString(), "target", target,
                            "method", task.method(), "days", task.options().perfDays(),
                            "expiresAt", lifecycle.expiresAt().toString()));
            sendStart(job, task);
        }
        if (!skips.isEmpty()) {
            tasks.appendSamplingSkips(tenantId, projectId, taskId, skips);
        }
        return created;
    }

    /** 手动停止该任务下仍有效的采样作业（重复停止幂等；不影响配置结果与其他任务）。 */
    public CollectTask stopSampling(UUID tenantId, UUID projectId, UUID actor, UUID taskId) {
        projectGuard.requireWritable(projectId);
        CollectTask task = tasks.find(tenantId, projectId, taskId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "采集任务不存在"));
        Instant now = clock.instant();
        int stopped = 0;
        for (PerfSampling job : sampling.findByTask(tenantId, projectId, taskId)) {
            if (!job.running()) {
                continue;
            }
            SamplingLifecycle next = job.lifecycle().stop(SamplingLifecycle.StopReason.MANUAL);
            if (next == job.lifecycle()) {
                continue;
            }
            PerfSampling updated = job.withLifecycle(next, now);
            if (sampling.update(updated, job.lifecycle().revision())) {
                stopped++;
                sendStop(updated, task);
            }
        }
        if (stopped > 0) {
            audit(tenantId, actor, projectId, AuditActions.SAMPLING_STOP, taskId.toString(),
                    Map.of("taskId", taskId.toString(), "count", stopped, "reason", "manual"));
        }
        return tasks.find(tenantId, projectId, taskId).orElse(task);
    }

    /**
     * 项目归档：同一事务内把项目全部未结束作业置为 stopping/project_archived，提交后通知节点停采；
     * 节点离线时保留 stopping 由调度器重试；取消归档不恢复旧作业。
     */
    public int stopForArchivedProject(UUID tenantId, UUID projectId) {
        Instant now = clock.instant();
        List<PerfSampling> active = sampling.findAllActive(tenantId).stream()
                .filter(job -> job.projectId().equals(projectId) && job.running())
                .toList();
        List<StopNotice> notices = new ArrayList<>();
        for (PerfSampling job : active) {
            SamplingLifecycle next = job.lifecycle().stop(SamplingLifecycle.StopReason.PROJECT_ARCHIVED);
            if (next == job.lifecycle()) {
                continue;
            }
            PerfSampling updated = job.withLifecycle(next, now);
            if (sampling.update(updated, job.lifecycle().revision())) {
                tasks.find(tenantId, projectId, job.taskId())
                        .ifPresent(task -> notices.add(new StopNotice(updated, task)));
            }
        }
        if (!notices.isEmpty()) {
            try {
                auditService.record(projectId, AuditActions.SAMPLING_STOP, projectId.toString(),
                        Map.of("reason", "project_archived", "count", notices.size()));
            } catch (RuntimeException e) {
                log.warn("archive sampling stop audit failed: {}", e.getMessage());
            }
            Runnable notify = () -> {
                for (StopNotice notice : notices) {
                    try {
                        sendStop(notice.job(), notice.task());
                    } catch (RuntimeException e) {
                        log.warn("archive stop notice failed for sampling {}: {}", notice.job().id(), e.getMessage());
                    }
                }
            };
            afterCommit(() -> TenantContext.runAs(tenantId.toString(), "sampling-archive", notify));
        }
        return notices.size();
    }

    /** 处理节点 SamplingReport：按 sampling_id + revision 幂等更新状态与最近成功时间。 */
    public void applyReport(UUID tenantId, UUID projectId, UUID nodeId, Report report) {
        if (report == null || report.samplingId() == null || report.samplingId().isBlank()) {
            return;
        }
        UUID samplingId;
        try {
            samplingId = UUID.fromString(report.samplingId().trim());
        } catch (IllegalArgumentException e) {
            log.debug("ignore sampling report with invalid id {}", report.samplingId());
            return;
        }
        PerfSampling job = sampling.find(tenantId, projectId, samplingId).orElse(null);
        if (job == null || !job.nodeId().equals(nodeId)) {
            log.debug("ignore sampling report {} for unknown job or mismatched node {}", samplingId, nodeId);
            return;
        }
        SamplingLifecycle.Status observed = parseStatus(report.status());
        if (observed == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "采样状态不合法");
        }
        Instant now = clock.instant();
        SamplingLifecycle next = job.lifecycle().report(report.revision(), observed, now);
        Instant sampledAt = report.lastSampledAt() != null ? report.lastSampledAt() : job.lastSampledAt();
        int failures = Math.max(0, report.failureCount());
        String reason = truncate(report.failureReason(), 64);
        PerfSampling updated = job.withReport(next, sampledAt, failures, reason, now);
        if (!sampling.update(updated, job.lifecycle().revision())) {
            log.debug("sampling report {} lost optimistic update", samplingId);
            return;
        }
        if (next.status() != job.lifecycle().status()) {
            if (next.status() == SamplingLifecycle.Status.FAILED) {
                audit(tenantId, nodeId, projectId, AuditActions.SAMPLING_FAILED, samplingId.toString(),
                        Map.of("taskId", job.taskId().toString(), "hostId", job.hostId().toString(),
                                "reason", reason == null ? "" : reason));
            } else if (next.status() == SamplingLifecycle.Status.STOPPED) {
                audit(tenantId, nodeId, projectId, AuditActions.SAMPLING_STOP, samplingId.toString(),
                        Map.of("taskId", job.taskId().toString(), "hostId", job.hostId().toString(),
                                "reason", next.stopReason() == null ? "" : next.stopReason().name().toLowerCase(Locale.ROOT)));
            }
        }
        if (!next.status().name().equals("PENDING") && !next.status().name().equals("RUNNING")
                && !next.status().name().equals("DEGRADED") && !next.status().name().equals("STOPPING")) {
            delivered.remove(samplingId);
        }
    }

    /**
     * 收到可归属到同一主机且当前有效的 Agent 性能上报：停止对应主机无代理作业（agent_takeover）。
     * 仅当指标时间在当前窗口内才触发，历史补采/安装结果/旧标签不触发。
     */
    public boolean onAgentMetric(UUID tenantId, UUID projectId, UUID hostId, Instant metricTs) {
        if (hostId == null || metricTs == null) {
            return false;
        }
        Instant now = clock.instant();
        if (metricTs.isBefore(now.minus(AGENT_CURRENT_WINDOW_BACK))
                || metricTs.isAfter(now.plus(AGENT_CURRENT_WINDOW_FORWARD))) {
            return false;
        }
        PerfSampling job = sampling.findActiveByHost(tenantId, projectId, hostId).orElse(null);
        if (job == null || !job.running()) {
            return false;
        }
        SamplingLifecycle next = job.lifecycle().stop(SamplingLifecycle.StopReason.AGENT_TAKEOVER);
        if (next == job.lifecycle()) {
            return false;
        }
        PerfSampling updated = job.withLifecycle(next, now);
        if (!sampling.update(updated, job.lifecycle().revision())) {
            return false;
        }
        CollectTask task = tasks.find(tenantId, projectId, job.taskId()).orElse(null);
        if (task != null) {
            sendStop(updated, task);
        }
        audit(tenantId, job.nodeId(), projectId, AuditActions.SAMPLING_TAKEOVER, job.id().toString(),
                Map.of("taskId", job.taskId().toString(), "hostId", hostId.toString(),
                        "target", job.target(), "reason", "agent_takeover"));
        return true;
    }

    /** 调度器逐租户推进：到期/授权耗尽、在线续期、补发未确认的 start/stop 指令。 */
    public int reconcileTenant(UUID tenantId) {
        Instant now = clock.instant();
        int changed = 0;
        for (PerfSampling job : sampling.findAllActive(tenantId)) {
            SamplingLifecycle lifecycle = job.lifecycle();
            SamplingLifecycle advanced = lifecycle.at(now);
            if (advanced != lifecycle) {
                PerfSampling updated = job.withLifecycle(advanced, now);
                if (sampling.update(updated, lifecycle.revision())) {
                    job = updated;
                    changed++;
                    if (!job.active()) {
                        delivered.remove(job.id());
                    }
                }
            }
            CollectTask task = tasks.find(tenantId, job.projectId(), job.taskId()).orElse(null);
            if (task == null) {
                continue;
            }
            if (job.lifecycle().status() == SamplingLifecycle.Status.STOPPING) {
                if (!Long.valueOf(job.lifecycle().revision()).equals(delivered.get(job.id()))) {
                    sendStop(job, task);
                }
                continue;
            }
            if (!job.running()) {
                continue;
            }
            if (!projectGuard.isWritable(job.projectId())) {
                continue;
            }
            // 原授权已耗尽的在线作业仍须复核，只有成功落库的新授权才能恢复采样。
            SamplingLifecycle next = job.lifecycle().renew(now);
            if (next.revision() > job.lifecycle().revision()
                    && channel.samplingNodeOnline(tenantId, job.projectId(), job.nodeId())
                    && credentialsValidForJob(tenantId, job.projectId(), job.nodeId(), task.options(),
                    job.hostId())) {
                PerfSampling updated = job.withLifecycle(next, now);
                if (sampling.update(updated, job.lifecycle().revision())) {
                    job = updated;
                    changed++;
                    audit(tenantId, task.createdBy(), job.projectId(), AuditActions.SAMPLING_RENEW,
                            job.id().toString(), Map.of("taskId", job.taskId().toString(),
                                    "revision", next.revision(), "authorizedUntil",
                                    next.authorizedUntil().toString()));
                }
            }
            if (job.lifecycle().canSample(now)
                    && !Long.valueOf(job.lifecycle().revision()).equals(delivered.get(job.id()))) {
                sendStart(job, task);
            }
        }
        return changed;
    }

    /** 任务下逐主机采样作业分页（A-04）。 */
    public List<PerfSampling> listJobs(UUID tenantId, UUID projectId, UUID taskId, long offset, int limit) {
        return sampling.findPageByTask(tenantId, projectId, taskId, offset, limit);
    }

    public long countJobs(UUID tenantId, UUID projectId, UUID taskId) {
        return sampling.countByTask(tenantId, projectId, taskId);
    }

    public List<SamplingSkip> skips(UUID tenantId, UUID projectId, UUID taskId) {
        return tasks.findSamplingSkips(tenantId, projectId, taskId);
    }

    private boolean credentialsValidForJob(UUID tenantId, UUID projectId, UUID nodeId, CollectTaskOptions options,
                                           UUID hostId) {
        Map<String, String> versions = options.credentialVersions();
        if (versions.isEmpty()) {
            return false;
        }
        for (Map.Entry<String, String> entry : versions.entrySet()) {
            Optional<CredentialMetadata> found = credentials.find(tenantId, projectId, entry.getKey());
            if (found.isEmpty()) {
                return false;
            }
            CredentialMetadata metadata = found.get();
            if (!"ready".equals(metadata.cleanupStatus()) || metadata.autoDelete()
                    || !metadata.nodeId().equals(nodeId) || !metadata.version().equals(entry.getValue())) {
                return false;
            }
        }
        return sampling.hostExists(tenantId, projectId, hostId);
    }

    private void sendStart(PerfSampling job, CollectTask task) {
        SamplingControlDispatch control = dispatch(job, task);
        try {
            channel.startSampling(job.tenantId(), job.projectId(), job.nodeId(), job.taskId().toString(), control);
            delivered.put(job.id(), job.lifecycle().revision());
        } catch (RuntimeException e) {
            log.debug("start_sampling {} rev {} not delivered: {}", job.id(), job.lifecycle().revision(),
                    e.getMessage());
        }
    }

    private void sendStop(PerfSampling job, CollectTask task) {
        SamplingControlDispatch control = dispatch(job, task);
        try {
            channel.stopSampling(job.tenantId(), job.projectId(), job.nodeId(), job.taskId().toString(), control);
            delivered.put(job.id(), job.lifecycle().revision());
        } catch (RuntimeException e) {
            log.debug("stop_sampling {} rev {} not delivered: {}", job.id(), job.lifecycle().revision(),
                    e.getMessage());
        }
    }

    private static SamplingControlDispatch dispatch(PerfSampling job, CollectTask task) {
        SamplingLifecycle lifecycle = job.lifecycle();
        return new SamplingControlDispatch(job.id().toString(), lifecycle.revision(),
                job.projectId().toString(), job.hostId().toString(), job.target(), job.method(),
                task.options().credentialAlias(), task.options().jumpHosts(), task.options().credentialVersions(),
                task.createdBy() == null ? "" : task.createdBy().toString(),
                lifecycle.startedAt().getEpochSecond(), lifecycle.expiresAt().getEpochSecond(),
                lifecycle.issuedAt().getEpochSecond(), lifecycle.authorizedUntil().getEpochSecond(),
                lifecycle.stopReason() == null ? "" : lifecycle.stopReason().name().toLowerCase(Locale.ROOT));
    }

    private void audit(UUID tenantId, UUID actor, UUID projectId, String action, String target,
                       Map<String, Object> detail) {
        try {
            auditService.record(tenantId, actor, projectId, action, target, detail);
        } catch (RuntimeException e) {
            log.warn("sampling audit failed action={} target={}: {}", action, target, e.getMessage());
        }
    }

    private static void afterCommit(Runnable runnable) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    runnable.run();
                }
            });
        } else {
            runnable.run();
        }
    }

    private static SamplingLifecycle.Status parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "running" -> SamplingLifecycle.Status.RUNNING;
            case "degraded" -> SamplingLifecycle.Status.DEGRADED;
            case "completed" -> SamplingLifecycle.Status.COMPLETED;
            case "stopped" -> SamplingLifecycle.Status.STOPPED;
            case "failed" -> SamplingLifecycle.Status.FAILED;
            default -> null;
        };
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    /** 节点 SamplingReport 输入。 */
    public record Report(String samplingId, long revision, String status, Instant lastSampledAt,
                         int failureCount, String failureReason) {}

    private record StopNotice(PerfSampling job, CollectTask task) {}
}
