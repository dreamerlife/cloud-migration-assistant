package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import com.cma.discovery.domain.AgentHostSupportRepository;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.ConnectionReport;
import com.cma.discovery.domain.HostReport;
import com.cma.discovery.domain.HostReportRepository;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.IpAddresses;
import com.cma.discovery.domain.PerfSamplingRepository;
import com.cma.discovery.domain.TaskEventReport;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 节点上报的采集结果处理（T2-07）：TaskEvent 更新任务状态/进度/失败明细，
 * HostBatch 写入主机与快照并按来源优先级合并（T2-08），ConnectionBatch 合并连接记录。
 * 按 (node_id, seq) 的幂等由 cma-node-gateway 的上报账本保证；归档项目上报在此拒绝（40302）。
 */
@Service
public class CollectTaskReportService {

    private static final Logger log = LoggerFactory.getLogger(CollectTaskReportService.class);
    private static final int MAX_TARGET_LENGTH = 255;
    private static final int MAX_REASON_LENGTH = 64;
    private static final int MAX_DETAIL_LENGTH = 1000;

    private final CollectTaskRepository tasks;
    private final HostReportRepository hosts;
    private final MiddlewareDetectionService detection;
    private final ActiveProjectGuard projectGuard;
    private final CredentialService credentials;
    private final CredentialReleaseExecutor credentialReleaseExecutor;
    private final ObjectMapper mapper;
    private AgentHostSupportRepository agentHostSupport;
    private CloudSyncService cloudSyncService;
    private AuditService auditService;
    private PerfSamplingRepository samplingRepository;
    private SamplingService samplingService;
    private final Clock clock;

    public CollectTaskReportService(CollectTaskRepository tasks, HostReportRepository hosts,
                                    MiddlewareDetectionService detection, ActiveProjectGuard projectGuard,
                                    CredentialService credentials, CredentialReleaseExecutor credentialReleaseExecutor,
                                    ObjectMapper mapper, Clock clock) {
        this.tasks = tasks;
        this.hosts = hosts;
        this.detection = detection;
        this.projectGuard = projectGuard;
        this.credentials = credentials;
        this.credentialReleaseExecutor = credentialReleaseExecutor;
        this.mapper = mapper;
        this.clock = clock;
    }

    /**
     * 应用节点上报的任务状态与进度：仅接受 running / completed / failed / cancelled；
     * 任务不存在或不属于该节点时忽略（节点可能上报已删除任务），归档项目直接拒绝 40302。
     * 仅单次任务首次进入 completed 并提交后，按创建时绑定的主凭据版本与 autoDelete 异步清理。
     */
    public void applyTaskEvent(UUID tenantId, UUID projectId, UUID nodeId, TaskEventReport report) {
        projectGuard.requireWritable(projectId);
        if (report == null || report.taskId() == null || report.taskId().isBlank()) {
            return;
        }
        CollectTaskStatus status;
        try {
            status = CollectTaskStatus.parse(report.status());
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "任务状态不合法");
        }
        if (!status.reportable()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "任务状态不合法");
        }
        UUID taskId = parseUuid(report.taskId());
        if (taskId == null) {
            return;
        }
        CollectTask task = tasks.find(tenantId, projectId, taskId).orElse(null);
        if (task == null || !task.nodeId().equals(nodeId)) {
            log.debug("ignore task event for unknown task {} from node {}", report.taskId(), nodeId);
            return;
        }
        Instant now = clock.instant();
        int percent = Math.max(0, Math.min(100, report.percent()));
        List<CollectTaskFailure> failures = new ArrayList<>();
        for (CollectTaskFailure failure : report.failures()) {
            if (failure == null) {
                continue;
            }
            failures.add(new CollectTaskFailure(truncate(failure.target(), MAX_TARGET_LENGTH),
                    truncate(failure.reason(), MAX_REASON_LENGTH), truncate(failure.detail(), MAX_DETAIL_LENGTH)));
        }
        CollectTask updated = task.withReported(status, percent, failures, now);
        if (tasks.updateRuntime(updated) && status == CollectTaskStatus.COMPLETED) {
            if (task.options().samplingEnabled()) {
                if (samplingService != null) {
                    samplingService.ensureJobsForCompletedTask(tenantId, projectId, taskId);
                }
            } else {
                scheduleCredentialRelease(updated);
            }
        }
    }

    @Autowired(required = false)
    public void setAgentHostSupport(AgentHostSupportRepository agentHostSupport) {
        this.agentHostSupport = agentHostSupport;
    }

    @Autowired(required = false)
    public void setCloudSyncService(CloudSyncService cloudSyncService) {
        this.cloudSyncService = cloudSyncService;
    }

    @Autowired(required = false)
    public void setAuditService(AuditService auditService) {
        this.auditService = auditService;
    }

    @Autowired(required = false)
    public void setSamplingRepository(PerfSamplingRepository samplingRepository) {
        this.samplingRepository = samplingRepository;
    }

    @Autowired(required = false)
    public void setSamplingService(SamplingService samplingService) {
        this.samplingService = samplingService;
    }

    /** 应用节点上报的主机采集结果（HostBatch）：校验来源枚举与 payload 后合并落库；云 API 批次先对账清理陈旧数据 */
    @Transactional
    public void applyHostBatch(UUID tenantId, UUID projectId, UUID nodeId, String taskId, List<HostReport> reports) {
        projectGuard.requireWritable(projectId);
        if (reports == null || reports.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        List<PreparedReport> prepared = new ArrayList<>();
        Map<CloudScopeKey, CloudScope> cloudScopes = new LinkedHashMap<>();
        for (HostReport report : reports) {
            if (report == null) {
                continue;
            }
            String ip = report.ip() == null ? null : report.ip().trim();
            String hostname = report.hostname() == null ? null : report.hostname().trim();
            if ((ip == null || ip.isEmpty()) && (hostname == null || hostname.isEmpty())) {
                continue;
            }
            HostSource source = HostSource.parse(report.source()).orElse(null);
            if (source == null) {
                log.warn("skip host report with unknown source '{}' from node {} task {}",
                        report.source(), nodeId, taskId);
                continue;
            }
            String payload = report.payloadJson() == null || report.payloadJson().isBlank()
                    ? "{}" : report.payloadJson();
            if (!validJson(payload)) {
                log.warn("skip host report with invalid payload json from node {} task {}", nodeId, taskId);
                continue;
            }
            Instant collectedAt = report.collectedAt() == null ? now : report.collectedAt();
            boolean skipHost = false;
            if (source == HostSource.CLOUD_API && cloudSyncService != null) {
                CloudSyncService.CloudPayload cloud = cloudSyncService.ingestFromHostPayload(
                        tenantId, projectId, payload, collectedAt).orElse(null);
                if (isCloudSummaryPayload(payload) || (cloud != null && cloud.summary())) {
                    // 无实例地域的摘要记录仅承载云资源与缺失项，不创建主机
                    skipHost = true;
                }
                if (cloud != null) {
                    CloudScopeKey key = new CloudScopeKey(cloud.provider(), cloud.region());
                    CloudScope scope = cloudScopes.computeIfAbsent(key,
                            ignored -> new CloudScope(key.provider(), key.region()));
                    if (cloud.completeSnapshot()) {
                        scope.complete = true;
                        cloud.resourceIdsByKind().forEach((kind, ids) -> scope.resourceIdsByKind
                                .computeIfAbsent(kind, ignored -> new LinkedHashSet<>()).addAll(ids));
                    }
                    scope.failedKinds.addAll(cloud.failedKinds());
                    if (!skipHost && cloud.instanceId() != null) {
                        scope.instanceIps.putIfAbsent(cloud.instanceId(), normalizeIp(ip));
                    }
                }
            }
            prepared.add(new PreparedReport(report, ip, hostname, source, payload, collectedAt, skipHost));
        }
        for (CloudScope scope : cloudScopes.values()) {
            if (!scope.complete) {
                continue;
            }
            CleanupResult cleanup = new CleanupResult();
            reconcileCloudHosts(tenantId, projectId, scope, cleanup, taskId);
            reconcileCloudResources(tenantId, projectId, scope, cleanup, taskId);
            recordCleanupAudit(tenantId, projectId, nodeId, taskId, scope, cleanup);
        }
        for (PreparedReport item : prepared) {
            if (item.skipHost()) {
                continue;
            }
            if (item.source() == HostSource.AGENT
                    && hosts.isDeletionTombstoned(tenantId, projectId, item.ip(), item.hostname(), now)) {
                log.info("ignore agent report for cloud-deleted host {} ({})", item.hostname(), item.ip());
                continue;
            }
            UUID hostId = hosts.saveHost(tenantId, projectId, item.ip(), item.hostname(), item.source(),
                    item.payload(), item.collectedAt());
            if (hostId != null) {
                detection.recompute(tenantId, projectId, hostId);
                if (item.source() == HostSource.AGENT) {
                    applyAgentCapabilities(tenantId, projectId, hostId, item.payload());
                    if (agentHostSupport != null) {
                        agentHostSupport.recordAgentReport(tenantId, projectId, hostId, nodeId, item.ip(),
                                item.collectedAt(), now);
                    }
                } else if (item.source() == HostSource.SSH) {
                    applyPermissionGaps(tenantId, projectId, hostId, item.payload());
                }
                bindSamplingTarget(tenantId, projectId, nodeId, taskId, item.report(), hostId);
            }
        }
    }

    /**
     * 清理本次云同步范围内云上已不存在的云主机，并去除旧版本因 IP 变化产生的重复主机。
     * 只要主机带有本次厂商/地域的 cloud_api 快照且实例已不在成功快照中，无论是否同时有 Agent/SSH 来源、
     * 是否存在评估/调整/风险/采样数据，均在事务内连同关联数据一并删除；
     * 主机仍关联其他厂商/地域的云实例时保留。实例采集失败或快照中没有任何实例时跳过清理，避免误删。
     */
    private void reconcileCloudHosts(UUID tenantId, UUID projectId, CloudScope scope, CleanupResult cleanup,
                                     String taskId) {
        if (scope.failedKinds.contains("instance")) {
            log.warn("cloud sync host cleanup skipped: instance collection failed provider={} region={} task={}",
                    scope.provider, scope.region, taskId);
            return;
        }
        if (scope.instanceIps.isEmpty()) {
            log.warn("cloud sync host cleanup skipped: empty instance snapshot provider={} region={} task={}",
                    scope.provider, scope.region, taskId);
            return;
        }
        List<HostReportRepository.CloudHostRecord> existing =
                hosts.findCloudHosts(tenantId, projectId, scope.provider, scope.region);
        if (existing == null || existing.isEmpty()) {
            return;
        }
        Map<String, HostReportRepository.CloudHostRecord> keepByInstance = new HashMap<>();
        for (HostReportRepository.CloudHostRecord record : existing) {
            if (record.instanceId() == null || !scope.instanceIps.containsKey(record.instanceId())) {
                continue;
            }
            String targetIp = scope.instanceIps.get(record.instanceId());
            HostReportRepository.CloudHostRecord current = keepByInstance.get(record.instanceId());
            if (current == null || prefersIp(record, current, targetIp)) {
                keepByInstance.put(record.instanceId(), record);
            }
        }
        Set<String> targetIps = new HashSet<>(scope.instanceIps.values());
        for (HostReportRepository.CloudHostRecord record : existing) {
            boolean keep;
            if (record.instanceId() != null && scope.instanceIps.containsKey(record.instanceId())) {
                HostReportRepository.CloudHostRecord chosen = keepByInstance.get(record.instanceId());
                keep = chosen != null && chosen.hostId().equals(record.hostId());
            } else if (record.instanceId() == null && record.ip() != null && targetIps.contains(record.ip())) {
                // 旧版本快照缺少 instance_id 时，保留与本次实例 IP 一致的主机，由 saveHost 按 IP 回退接管
                keep = true;
            } else {
                keep = false;
            }
            if (!keep && !hosts.hasCloudPresenceOutsideScope(tenantId, projectId, record.hostId(),
                    scope.provider, scope.region)) {
                hosts.deleteHost(tenantId, projectId, record.hostId());
                cleanup.deletedHosts++;
            }
        }
    }

    /**
     * 清理本次同步结果中已不存在的云资源。失败类型不清理；某类型返回空列表时也不清理该类型，
     * 避免把空结果当作云上资源已全部删除。
     */
    private void reconcileCloudResources(UUID tenantId, UUID projectId, CloudScope scope, CleanupResult cleanup,
                                         String taskId) {
        if (cloudSyncService == null) {
            return;
        }
        Set<String> skippedEmptyKinds = new LinkedHashSet<>();
        for (Map.Entry<String, Set<String>> entry : scope.resourceIdsByKind.entrySet()) {
            String kind = entry.getKey();
            if (scope.failedKinds.contains(kind)) {
                continue;
            }
            Set<String> ids = entry.getValue();
            if (ids == null || ids.isEmpty()) {
                skippedEmptyKinds.add(kind);
                continue;
            }
            int deleted = cloudSyncService.deleteStaleResources(
                    tenantId, projectId, scope.provider, scope.region, kind, ids);
            if (deleted > 0) {
                cleanup.deletedResources.put(kind, deleted);
            }
        }
        if (!skippedEmptyKinds.isEmpty()) {
            log.warn("cloud sync resource cleanup skipped for empty kind result: provider={} region={} kinds={} task={}",
                    scope.provider, scope.region, skippedEmptyKinds, taskId);
        }
    }

    private void recordCleanupAudit(UUID tenantId, UUID projectId, UUID nodeId, String taskId,
                                    CloudScope scope, CleanupResult cleanup) {
        if (auditService == null || (cleanup.deletedHosts == 0 && cleanup.deletedResources.isEmpty())) {
            return;
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("taskId", taskId == null ? "" : taskId);
        detail.put("deletedHosts", cleanup.deletedHosts);
        detail.put("deletedResources", cleanup.deletedResources);
        try {
            auditService.record(tenantId, nodeId, projectId, AuditActions.CLOUD_SYNC_RECONCILE,
                    scope.provider + ":" + scope.region, detail);
        } catch (RuntimeException e) {
            log.warn("cloud sync cleanup audit failed region={}:{}: {}",
                    scope.provider, scope.region, e.getMessage());
        }
    }

    private static boolean prefersIp(HostReportRepository.CloudHostRecord candidate,
                                     HostReportRepository.CloudHostRecord current, String targetIp) {
        if (targetIp == null) {
            return false;
        }
        return targetIp.equals(candidate.ip()) && !targetIp.equals(current.ip());
    }

    private static String normalizeIp(String ip) {
        if (ip == null) {
            return null;
        }
        String trimmed = ip.trim();
        return IpAddresses.isIpLiteral(trimmed) ? IpAddresses.normalizeIp(trimmed) : null;
    }

    private record PreparedReport(HostReport report, String ip, String hostname, HostSource source,
                                  String payload, Instant collectedAt, boolean skipHost) {
    }

    private record CloudScopeKey(String provider, String region) {
    }

    private static final class CleanupResult {
        private int deletedHosts;
        private final Map<String, Integer> deletedResources = new LinkedHashMap<>();
    }

    private static final class CloudScope {
        private final String provider;
        private final String region;
        private boolean complete;
        private final Map<String, String> instanceIps = new LinkedHashMap<>();
        private final Map<String, Set<String>> resourceIdsByKind = new LinkedHashMap<>();
        private final Set<String> failedKinds = new HashSet<>();

        private CloudScope(String provider, String region) {
            this.provider = provider;
            this.region = region;
        }
    }

    /**
     * 记录配置任务目标到已合并主机的绑定（A-04）：节点 HostRecord.ip 保留原始目标（IP 或主机名），
     * 按任务 targets 精确匹配后写入绑定；若配置任务已完成（HostBatch 乱序到达）则幂等触发作业创建。
     */
    private void bindSamplingTarget(UUID tenantId, UUID projectId, UUID nodeId, String taskIdText,
                                    HostReport report, UUID hostId) {
        if (samplingRepository == null) {
            return;
        }
        UUID taskId = parseUuid(taskIdText);
        if (taskId == null) {
            return;
        }
        CollectTask task = tasks.find(tenantId, projectId, taskId).orElse(null);
        if (task == null || !task.nodeId().equals(nodeId) || !task.options().samplingEnabled()) {
            return;
        }
        String reportIp = report.ip() == null ? null : report.ip().trim();
        String reportHost = report.hostname() == null ? null : report.hostname().trim();
        String matched = null;
        for (String candidate : task.targets()) {
            if (candidate.equalsIgnoreCase(reportIp) || candidate.equalsIgnoreCase(reportHost)) {
                matched = candidate;
                break;
            }
        }
        if (matched == null) {
            return;
        }
        samplingRepository.saveBinding(tenantId, projectId, taskId, matched, hostId);
        if (task.status() == CollectTaskStatus.COMPLETED && samplingService != null) {
            samplingService.ensureJobsForCompletedTask(tenantId, projectId, taskId);
        }
    }

    private boolean isCloudSummaryPayload(String payload) {
        try {
            JsonNode cloud = mapper.readTree(payload).path("cloud");
            return cloud.path("summary").asBoolean(false);
        } catch (JsonProcessingException e) {
            return false;
        }
    }

    /** 应用节点上报的连接记录（ConnectionBatch）：按项目与源 IP 解析源主机后去重合并 */
    public void applyConnectionBatch(UUID tenantId, UUID projectId, UUID nodeId, List<ConnectionReport> reports) {
        projectGuard.requireWritable(projectId);
        if (reports == null || reports.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        for (ConnectionReport report : reports) {
            if (report == null) {
                continue;
            }
            String srcIp = report.srcIp() == null ? "" : report.srcIp().trim();
            String dstIp = report.dstIp() == null ? "" : report.dstIp().trim();
            if (!IpAddresses.isIpLiteral(srcIp) || !IpAddresses.isIpLiteral(dstIp)) {
                log.debug("skip connection with invalid ip from node {}: {} -> {}", nodeId, srcIp, dstIp);
                continue;
            }
            Instant first = report.firstSeen() == null ? now : report.firstSeen();
            Instant last = report.lastSeen() == null ? first : report.lastSeen();
            hosts.saveConnection(tenantId, projectId, srcIp, dstIp, report.dstPort(), report.process(), first, last,
                    report.count(), report.protocol(), report.processArgs());
        }
    }

    /**
     * 任务成功状态提交后再异步删除凭据：事务内先注册 afterCommit 回调，提交后投递到独立线程，
     * 避免在节点上报流回调线程（持有连接流锁并同步等待 CredentialResponse）内删除导致超时。
     */
    private void scheduleCredentialRelease(CollectTask task) {
        String alias = task.options().credentialAlias();
        if (alias == null || alias.isBlank() || !task.options().credentialVersions().containsKey(alias)) {
            return;
        }
        UUID tenantId = task.tenantId();
        UUID projectId = task.projectId();
        UUID actor = task.createdBy();
        UUID nodeId = task.nodeId();
        Runnable cleanup = () -> TenantContext.runAs(tenantId.toString(), nodeId.toString(), () -> {
            try {
                credentials.releaseAfterTask(tenantId, projectId, actor, alias,
                        task.options().credentialVersions().get(alias));
            } catch (RuntimeException e) {
                // 任务成功状态已落库；凭据自动删除失败不阻断状态回报，记录告警供排查
                log.warn("failed to auto-delete credential {} after task {}: {}", alias, task.id(), e.getMessage());
            }
        });
        Runnable dispatch = () -> {
            try {
                credentialReleaseExecutor.execute(cleanup);
            } catch (RuntimeException e) {
                log.warn("failed to schedule auto-delete credential {} after task {}: {}",
                        alias, task.id(), e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch.run();
                }
            });
        } else {
            dispatch.run();
        }
    }

    private void applyAgentCapabilities(UUID tenantId, UUID projectId, UUID hostId, String payload) {
        if (agentHostSupport == null) {
            return;
        }
        try {
            JsonNode root = mapper.readTree(payload);
            JsonNode caps = root.path("agent_capabilities");
            if (caps.isMissingNode() || !caps.isObject()) {
                return;
            }
            String mode = caps.path("mode").asText("ebpf+poll");
            boolean fallback = caps.path("fallback").asBoolean(false) || "poll".equalsIgnoreCase(mode);
            String reason = caps.hasNonNull("fallback_reason") ? caps.path("fallback_reason").asText() : null;
            agentHostSupport.recordCapabilities(tenantId, projectId, hostId, mode, fallback, reason);
        } catch (JsonProcessingException e) {
            log.debug("failed to parse agent_capabilities for host {}: {}", hostId, e.getMessage());
        }
    }


    private void applyPermissionGaps(UUID tenantId, UUID projectId, UUID hostId, String payload) {
        if (agentHostSupport == null) {
            return;
        }
        try {
            JsonNode gaps = mapper.readTree(payload).path("gaps");
            if (!gaps.isArray()) {
                // 本次 SSH 采集没有权限相关 gap（含旧版/精简 payload）视为已补全
                agentHostSupport.recordPermissionGap(tenantId, projectId, hostId, false, null);
                return;
            }
            var reasons = new java.util.ArrayList<String>();
            for (JsonNode gap : gaps) {
                String item = gap.path("item").asText("");
                if ("network_process".equals(item) || "process_cmdline".equals(item)) {
                    String reason = gap.path("reason").asText("permission denied");
                    reasons.add(item + ": " + reason);
                }
            }
            if (!reasons.isEmpty()) {
                agentHostSupport.recordPermissionGap(tenantId, projectId, hostId, true, String.join("; ", reasons));
            } else {
                agentHostSupport.recordPermissionGap(tenantId, projectId, hostId, false, null);
            }
        } catch (JsonProcessingException e) {
            log.debug("failed to parse permission gaps for host {}", hostId);
        }
    }

    private boolean validJson(String payload) {
        try {
            mapper.readTree(payload);
            return true;
        } catch (JsonProcessingException e) {
            return false;
        }
    }

    private static UUID parseUuid(String value) {
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
