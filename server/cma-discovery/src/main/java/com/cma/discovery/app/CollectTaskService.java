package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.common.Ids;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.common.TokenDigests;
import com.cma.discovery.domain.AgentInstallToken;
import com.cma.discovery.domain.AgentInstallTokenRepository;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskDispatch;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.discovery.domain.CollectTaskJumpHost;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.CredentialType;
import com.cma.discovery.domain.NodeTaskChannel;
import com.cma.discovery.domain.TargetResolver;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 采集任务用例（T2-07，D-01、D-08）：创建（解析 IP / CIDR / 主机名，≤500）、列表、详情、
 * 重试失败主机、取消。创建与重试先落库再经 {@link NodeTaskChannel} 下发；节点离线返回 50301 且不保留任务。
 * 任务状态与节点上报一致，状态词表见 {@link CollectTaskStatus}。
 */
@Service
public class CollectTaskService {

    private static final Logger log = LoggerFactory.getLogger(CollectTaskService.class);

    static final int MAX_JUMP_HOSTS = 8;
    static final int MAX_ITEMS = 32;
    static final int MAX_ITEM_LENGTH = 64;
    static final int MAX_NAME_LENGTH = 128;
    private static final int STREAM_LIMIT = 200;
    private static final Set<String> METHODS = Set.of("ssh", "winrm");
    private static final Pattern ALIAS = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    private final CollectTaskRepository repository;
    private final CredentialRepository credentialRepository;
    private final AgentInstallTokenRepository agentTokens;
    private final NodeTaskChannel channel;
    private final ActiveProjectGuard projectGuard;
    private final AuditService audit;
    private final Clock clock;

    public CollectTaskService(CollectTaskRepository repository, CredentialRepository credentialRepository,
                              AgentInstallTokenRepository agentTokens, NodeTaskChannel channel,
                              ActiveProjectGuard projectGuard, AuditService audit, Clock clock) {
        this.repository = repository;
        this.credentialRepository = credentialRepository;
        this.agentTokens = agentTokens;
        this.channel = channel;
        this.projectGuard = projectGuard;
        this.audit = audit;
        this.clock = clock;
    }

    public PageResult<CollectTask> list(UUID tenantId, UUID projectId, PageQuery page) {
        List<CollectTask> items = repository.findPage(tenantId, projectId, page.offset(), page.size());
        long total = repository.count(tenantId, projectId);
        return PageResult.of(items, total, page);
    }

    public CollectTask get(UUID tenantId, UUID projectId, UUID taskId) {
        return repository.find(tenantId, projectId, taskId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "采集任务不存在"));
    }

    /** 进度推送快照：最近 200 个任务，按创建时间倒序 */
    public List<CollectTask> listRecent(UUID tenantId, UUID projectId) {
        return repository.findRecent(tenantId, projectId, STREAM_LIMIT);
    }

    /** 采集任务名称批量只读查询（供展示投影使用） */
    public Map<UUID, String> taskNames(UUID tenantId, UUID projectId, Collection<UUID> taskIds) {
        Map<UUID, String> names = new HashMap<>();
        if (tenantId == null || projectId == null || taskIds == null || taskIds.isEmpty()) {
            return names;
        }
        for (CollectTask task : repository.findByIds(tenantId, projectId, taskIds)) {
            names.put(task.id(), task.name());
        }
        return names;
    }

    /** 创建并下发采集任务；校验失败 40001、地址超过 500 个 40002、节点离线 50301 */
    public CollectTask create(UUID tenantId, UUID projectId, UUID actor, CreateCommand command) {
        projectGuard.requireWritable(projectId);
        if (command == null) {
            throw invalid("body", "请求体不能为空");
        }
        String name = validateName(command.name());
        String method = validateMethod(command.method());
        if (command.nodeId() == null) {
            throw invalid("nodeId", "不能为空");
        }
        List<String> targets = TargetResolver.resolve(command.targets());
        CollectTaskOptions options = validateOptions(tenantId, projectId, command.nodeId(), method,
                command.credentialAlias(), command.jumpHosts(), command.items(), command.perfDays(),
                command.concurrency(), command.samplingEnabled());
        Instant now = clock.instant();
        CollectTask task = new CollectTask(Ids.uuidv7(), tenantId, projectId, command.nodeId(), name, method,
                targets, options, CollectTaskStatus.PENDING, 0, List.of(), actor, null, now, now, null, null);
        return persistAndDispatch(task);
    }

    /**
     * 重试失败主机：仅针对原任务的 failures 中的 target 创建新任务并下发，成功主机不重复采集。
     * 原任务未结束或没有失败主机返回 40901。
     */
    public CollectTask retry(UUID tenantId, UUID projectId, UUID actor, UUID taskId) {
        return retry(tenantId, projectId, actor, taskId, null);
    }

    public record RetryCommand(List<String> targets, String credentialAlias) {}

    public CollectTask retry(UUID tenantId, UUID projectId, UUID actor, UUID taskId, RetryCommand command) {
        projectGuard.requireWritable(projectId);
        CollectTask original = get(tenantId, projectId, taskId);
        if (!original.terminal()) {
            throw new BizException(ErrorCode.CONFLICT, "任务尚未结束");
        }
        if (original.status() == CollectTaskStatus.STOPPED) {
            throw new BizException(ErrorCode.CONFLICT, "任务已停止，不能重试");
        }
        List<String> failedTargets = failedTargets(original.failures());
        if (failedTargets.isEmpty()) {
            throw new BizException(ErrorCode.CONFLICT, "没有失败主机可重试");
        }
        String alias = original.options().credentialAlias();
        if (command != null) {
            List<String> selected = command.targets();
            if (selected == null || selected.isEmpty() || selected.size() > TargetResolver.MAX_TARGETS
                    || new LinkedHashSet<>(selected).size() != selected.size()
                    || !failedTargets.containsAll(selected) || !original.targets().containsAll(selected)) {
                throw invalid("targets", "请选择原任务中失败的目标，且不能重复");
            }
            failedTargets = List.copyOf(selected);
            if (command.credentialAlias() != null) {
                alias = command.credentialAlias();
            }
        }
        CollectTaskOptions options = validateOptions(tenantId, projectId, original.nodeId(), original.method(),
                alias, original.options().jumpHosts(), original.options().items(),
                original.options().perfDays(), original.options().concurrency(), original.options().samplingEnabled());
        Instant now = clock.instant();
        String installToken = null;
        UUID tokenId = null;
        if ("agent".equals(original.method())) {
            // Agent 批量下发的重试需要新的一次性安装令牌，不能沿用到期/已用完的原令牌。
            installToken = TokenDigests.randomToken();
            tokenId = Ids.uuidv7();
            AgentInstallToken token = new AgentInstallToken(tokenId, tenantId, projectId, original.nodeId(),
                    Math.max(1, failedTargets.size()), 0, now.plus(AgentInstallService.TOKEN_TTL), actor, now);
            agentTokens.insert(token, TokenDigests.sha256Hex(installToken));
        }
        CollectTask retry = new CollectTask(Ids.uuidv7(), tenantId, projectId, original.nodeId(),
                retryName(original.name()), original.method(), failedTargets, options, CollectTaskStatus.PENDING, 0,
                List.of(), actor, original.id(), now, now, null, null);
        try {
            persistAndDispatch(retry, installToken);
        } catch (RuntimeException e) {
            if (tokenId != null) {
                agentTokens.delete(tenantId, projectId, tokenId);
            }
            throw e;
        }
        audit.record(tenantId, actor, projectId, AuditActions.COLLECT_TASK_RETRY, retry.id().toString(),
                Map.of("retryOf", taskId.toString(), "targetCount", failedTargets.size(),
                        "credentialChanged", !original.options().credentialAlias().equals(options.credentialAlias())));
        return retry;
    }

    /** 取消未结束的任务：向节点下发 TaskControl{action: cancel}，成功后将任务置为 cancelled */
    public CollectTask cancel(UUID tenantId, UUID projectId, UUID actor, UUID taskId) {
        projectGuard.requireWritable(projectId);
        CollectTask task = get(tenantId, projectId, taskId);
        if (task.terminal()) {
            throw new BizException(ErrorCode.CONFLICT, "任务已结束");
        }
        channel.cancel(tenantId, projectId, task.nodeId(), task.id().toString());
        CollectTask cancelled = task.withCancelled(clock.instant());
        if (!repository.updateRuntime(cancelled)) {
            throw new BizException(ErrorCode.CONFLICT, "任务已结束");
        }
        return cancelled;
    }

    /**
     * 删除已结束的任务记录：仅终态任务可删，未结束返回 40901；性能采样仍在进行时由仓储拒绝（40901）。
     * 删除任务记录与失败明细，重试任务保留但解除与原任务的引用；不删除主机、指标与审计记录。
     */
    public void delete(UUID tenantId, UUID projectId, UUID actor, UUID taskId) {
        projectGuard.requireWritable(projectId);
        CollectTask task = get(tenantId, projectId, taskId);
        if (!task.terminal()) {
            throw new BizException(ErrorCode.CONFLICT, "任务尚未结束，无法删除");
        }
        if (!repository.delete(tenantId, projectId, taskId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "采集任务不存在");
        }
        try {
            audit.record(tenantId, actor, projectId, AuditActions.COLLECT_TASK_DELETE, taskId.toString(),
                    Map.of("name", task.name()));
        } catch (RuntimeException e) {
            log.warn("collect task delete audit failed task={}: {}", taskId, e.getMessage());
        }
    }

    private CollectTask persistAndDispatch(CollectTask task) {
        return persistAndDispatch(task, null);
    }

    private CollectTask persistAndDispatch(CollectTask task, String installToken) {
        repository.insert(task);
        try {
            CollectTaskOptions options = task.options();
            channel.dispatch(task.tenantId(), task.projectId(), task.nodeId(), new CollectTaskDispatch(
                    task.id().toString(), task.projectId().toString(), task.method(), task.targets(),
                    options.credentialAlias(), options.jumpHosts(), options.items(), options.perfDays(),
                    options.concurrency(), task.createdBy().toString(), installToken, options.samplingEnabled()));
        } catch (RuntimeException e) {
            // 下发失败不保留任务记录（例如节点离线 50301）
            repository.delete(task.tenantId(), task.projectId(), task.id());
            throw e;
        }
        return task;
    }

    private String validateName(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw invalid("name", "不能为空");
        }
        if (value.length() > MAX_NAME_LENGTH) {
            throw invalid("name", "最大为 " + MAX_NAME_LENGTH);
        }
        return value;
    }

    private String validateMethod(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (!METHODS.contains(value)) {
            throw invalid("method", "取值为 ssh 或 winrm");
        }
        return value;
    }

    private CollectTaskOptions validateOptions(UUID tenantId, UUID projectId, UUID nodeId, String method,
                                               String credentialAlias, List<CollectTaskJumpHost> jumpHosts,
                                               List<String> items, Integer perfDays, Integer concurrency,
                                               boolean samplingEnabled) {
        String alias = validateAlias(credentialAlias, "credentialAlias");
        Map<String, String> versions = new TreeMap<>();
        CredentialMetadata main = validateCredential(tenantId, projectId, nodeId, alias, method,
                "credentialAlias", samplingEnabled);
        versions.put(alias, main.version());

        List<CollectTaskJumpHost> jumps = new ArrayList<>();
        if (jumpHosts != null && !jumpHosts.isEmpty()) {
            if (main.type() != CredentialType.SSH_PASSWORD && main.type() != CredentialType.SSH_KEY) {
                throw invalid("jumpHosts", "仅 SSH 采集支持跳板机");
            }
            if (jumpHosts.size() > MAX_JUMP_HOSTS) {
                throw invalid("jumpHosts", "最多 " + MAX_JUMP_HOSTS + " 级跳板机");
            }
            for (CollectTaskJumpHost jump : jumpHosts) {
                if (jump == null) {
                    throw invalid("jumpHosts", "跳板机配置不能为空");
                }
                String address = TargetResolver.normalizeJumpHostAddress(jump.address());
                String jumpAlias = validateAlias(jump.credentialAlias(), "jumpHosts");
                String field = "jumpHosts[" + jumps.size() + "].credentialAlias";
                CredentialMetadata hop = validateCredential(tenantId, projectId, nodeId, jumpAlias, "ssh",
                        field, samplingEnabled);
                if ("agent".equals(method) && hop.autoDelete()) {
                    throw invalid(field, AgentInstallService.RETAINED_CREDENTIAL_MESSAGE);
                }
                versions.put(jumpAlias, hop.version());
                jumps.add(new CollectTaskJumpHost(address, jumpAlias));
            }
        }

        List<String> normalizedItems = normalizeItems(items);
        int days = perfDays == null ? CollectTaskOptions.DEFAULT_PERF_DAYS : perfDays;
        CollectTaskOptions.requirePeriod(days);
        int limit = concurrency == null ? CollectTaskOptions.DEFAULT_CONCURRENCY : concurrency;
        if (limit < 1 || limit > 200) {
            throw invalid("concurrency", "范围为 1 ~ 200");
        }
        return new CollectTaskOptions(alias, jumps, normalizedItems, days, limit, samplingEnabled, versions);
    }

    private static String validateAlias(String raw, String field) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw invalid(field, "不能为空");
        }
        if (value.length() > 64 || !ALIAS.matcher(value).matches()) {
            throw invalid(field, "格式不正确");
        }
        return value;
    }

    private CredentialMetadata validateCredential(UUID tenantId, UUID projectId, UUID nodeId, String alias, String method,
                                              String field, boolean samplingEnabled) {
        CredentialMetadata metadata = credentialRepository.find(tenantId, projectId, alias)
                .orElseThrow(() -> invalid(field, "凭据不存在"));
        if (!metadata.nodeId().equals(nodeId)) {
            throw invalid(field, "凭据不在所选节点上");
        }
        metadata.requireReady();
        if ("cloud_api".equals(method) && metadata.type() != CredentialType.CLOUD_AK_SK) {
            throw invalid(field, "云同步需使用云 API 凭据");
        }
        if ("agent".equals(method) && metadata.autoDelete()) {
            throw invalid(field, AgentInstallService.RETAINED_CREDENTIAL_MESSAGE);
        }
        if ("agent".equals(method) && metadata.type() == CredentialType.CLOUD_AK_SK) {
            throw invalid(field, "Agent 安装需使用 SSH 或 WinRM 凭据");
        }
        if ("ssh".equals(method)
                && metadata.type() != CredentialType.SSH_PASSWORD && metadata.type() != CredentialType.SSH_KEY) {
            throw invalid(field, "SSH 采集需使用 SSH 凭据");
        }
        if ("winrm".equals(method) && metadata.type() != CredentialType.WINRM_PASSWORD) {
            throw invalid(field, "WinRM 采集需使用 winrm_password 凭据");
        }
        if (samplingEnabled && metadata.autoDelete()) {
            throw invalid(field, "持续采样需使用保留凭据");
        }
        return metadata;
    }

    private static List<String> normalizeItems(List<String> items) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        if (items.size() > MAX_ITEMS) {
            throw invalid("items", "最多 " + MAX_ITEMS + " 项");
        }
        Set<String> result = new LinkedHashSet<>();
        for (String item : items) {
            String value = item == null ? "" : item.trim();
            if (value.isEmpty()) {
                continue;
            }
            if (value.length() > MAX_ITEM_LENGTH) {
                throw invalid("items", "单项最大为 " + MAX_ITEM_LENGTH);
            }
            result.add(value);
        }
        return List.copyOf(result);
    }

    private static List<String> failedTargets(List<CollectTaskFailure> failures) {
        Set<String> targets = new LinkedHashSet<>();
        for (CollectTaskFailure failure : failures) {
            if (failure != null && failure.target() != null && !failure.target().isBlank()) {
                targets.add(failure.target().trim());
            }
        }
        return List.copyOf(targets);
    }

    private static String retryName(String original) {
        String suffix = "（重试）";
        int max = MAX_NAME_LENGTH - suffix.length();
        String base = original == null ? "" : original;
        if (base.length() > max) {
            base = base.substring(0, max);
        }
        return base + suffix;
    }

    private static BizException invalid(String field, String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message, List.of(new FieldViolation(field, message)));
    }

    /** 创建采集任务的输入（由接口层校验并传入） */
    public record CreateCommand(String name, UUID nodeId, String method, List<String> targets,
                                String credentialAlias, List<CollectTaskJumpHost> jumpHosts, List<String> items,
                                Integer perfDays, Integer concurrency, boolean samplingEnabled) {
    }
}
