package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.common.Ids;
import com.cma.common.TokenDigests;
import com.cma.discovery.domain.AgentControlRecord;
import com.cma.discovery.domain.AgentControlRepository;
import com.cma.discovery.domain.AgentDeployResult;
import com.cma.discovery.domain.AgentHostSupportRepository;
import com.cma.discovery.domain.AgentHostSupportRepository.KnownHost;
import com.cma.discovery.domain.AgentInstallToken;
import com.cma.discovery.domain.AgentInstallTokenRepository;
import com.cma.discovery.domain.AgentOsSupport;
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
import com.cma.discovery.domain.TargetResolver;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Agent 安装用例（T3-02，D-03、ADR-10）：
 * 1. 生成 7 天有效的安装令牌与一键安装命令（数据库仅保存 SHA-256 摘要）；
 * 2. 经 SSH/WinRM 批量下发 Agent，自动跳过 3.2.2 不支持的系统并改走无代理采集且单独计数；
 * 3. 记录安装前能力探测结果，对无 eBPF 回退系统打「依赖不完整」标记并统计计数。
 */
@Service
public class AgentInstallService {

    private static final Logger log = LoggerFactory.getLogger(AgentInstallService.class);
    static final String RETAINED_CREDENTIAL_MESSAGE = "Agent 批量下发需使用保留凭据";

    /** Agent 安装令牌有效期 7 天（PRD D-03）。 */
    public static final Duration TOKEN_TTL = Duration.ofDays(7);
    /** Agent 远程控制指令有效期：过期后采集节点不再下发、Agent 不再执行。 */
    public static final Duration CONTROL_TTL = Duration.ofSeconds(120);
    public static final int DEFAULT_MAX_USES = 100;
    public static final int MAX_USES_LIMIT = 1000;
    private static final Set<String> DEPLOY_METHODS = Set.of("ssh", "winrm");
    private static final java.util.regex.Pattern SERVER_ADDR =
            java.util.regex.Pattern.compile("^[A-Za-z0-9.:_-]+$");
    private static final java.util.regex.Pattern CONSOLE_URL =
            java.util.regex.Pattern.compile("^https?://[A-Za-z0-9.:_-]+(/[A-Za-z0-9._-]*)*$");

    private final AgentInstallTokenRepository tokenRepository;
    private final AgentHostSupportRepository hostSupportRepository;
    private final AgentControlRepository controlRepository;
    private final CollectTaskRepository taskRepository;
    private final CredentialRepository credentialRepository;
    private final NodeTaskChannel nodeTaskChannel;
    private final ActiveProjectGuard projectGuard;
    private final AuditService auditService;
    private final Clock clock;
    private final String defaultServerAddr;
    private final String defaultConsoleUrl;
    private final boolean defaultInsecure;
    private final TransactionTemplate fallbackTx;

    public AgentInstallService(
            AgentInstallTokenRepository tokenRepository,
            AgentHostSupportRepository hostSupportRepository,
            AgentControlRepository controlRepository,
            CollectTaskRepository taskRepository,
            CredentialRepository credentialRepository,
            NodeTaskChannel nodeTaskChannel,
            ActiveProjectGuard projectGuard,
            AuditService auditService,
            Clock clock,
            @Value("${cma.agent.default-server-addr:}") String defaultServerAddr,
            @Value("${cma.agent.default-console-url:}") String defaultConsoleUrl,
            @Value("${cma.agent.default-insecure:false}") boolean defaultInsecure,
            PlatformTransactionManager transactionManager) {
        this.tokenRepository = tokenRepository;
        this.hostSupportRepository = hostSupportRepository;
        this.controlRepository = controlRepository;
        this.taskRepository = taskRepository;
        this.credentialRepository = credentialRepository;
        this.nodeTaskChannel = nodeTaskChannel;
        this.projectGuard = projectGuard;
        this.auditService = auditService;
        this.clock = clock;
        this.defaultServerAddr = blankOrDefault(defaultServerAddr, "");
        this.defaultConsoleUrl = stripTrailingSlash(blankOrDefault(defaultConsoleUrl, ""));
        this.defaultInsecure = defaultInsecure;
        if (transactionManager == null) {
            this.fallbackTx = null;
        } else {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.fallbackTx = template;
        }
    }

    /** 一键安装命令的默认参数：Agent 接入地址与控制台地址均不再内置本机回环默认值 */
    public record InstallInfo(String serverAddr, String consoleUrl, boolean insecure) {
    }

    public record CreateTokenCommand(UUID nodeId, Integer maxUses, String serverAddr, String consoleUrl,
                                     Boolean insecure) {

        public CreateTokenCommand(UUID nodeId, Integer maxUses, String serverAddr, String consoleUrl) {
            this(nodeId, maxUses, serverAddr, consoleUrl, null);
        }
    }

    /** 前端生成一键安装命令前读取的默认接入地址与控制台校验选项 */
    public InstallInfo installInfo() {
        return new InstallInfo(defaultServerAddr, defaultConsoleUrl, defaultInsecure);
    }

    public record CreatedInstallToken(UUID id, String token, Instant expiresAt, int maxUses,
                                      String serverAddr, String installCommand, String installCommandWindows) {
    }

    public record DeployCommand(UUID nodeId, String method, List<String> targets, String credentialAlias,
                                List<CollectTaskJumpHost> jumpHosts, Integer concurrency,
                                Boolean fallbackToAgentless) {
    }

    /** 远程控制指令结果：POST 响应 status=issued 表示已下发待确认，并不代表 Agent 已执行成功。 */
    public record AgentControlResult(UUID hostId, String hostIp, String action, String controlId,
                                     String status, String error, Instant issuedAt, Instant expiresAt,
                                     Instant completedAt) {
    }

    /**
     * 远程控制 Agent（stop | uninstall）：按 Agent 上报地址定向发往所属采集节点，写审计。
     * 下发前生成 controlId 与有效期并落库；返回 status=issued（已下发待 Agent 确认），
     * 执行结果由 Agent 经采集节点回传后更新，通过 {@link #controlStatus} 查询。
     */
    public AgentControlResult controlAgent(UUID tenantId, UUID projectId, UUID actor, UUID hostId, String action) {
        projectGuard.requireWritable(projectId);
        if (hostId == null) {
            throw invalid("hostId", "不能为空");
        }
        String normalizedAction = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        if (!"stop".equals(normalizedAction) && !"uninstall".equals(normalizedAction)) {
            throw invalid("action", "取值为 stop 或 uninstall");
        }
        AgentHostSupportRepository.HostAgentState agentState = hostSupportRepository
                .findAgentState(tenantId, projectId, hostId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "主机不存在"));
        if (AgentStatus.UNINSTALLED.equals(agentState.status())) {
            throw new BizException(ErrorCode.CONFLICT, "Agent 已卸载，请重新安装后再操作");
        }
        UUID nodeId = agentState.nodeId();
        String hostIp = agentState.hostIp();
        if (nodeId == null || hostIp == null || hostIp.isBlank()) {
            throw new BizException(ErrorCode.CONFLICT, "尚未确认 Agent 连接信息，请等待 Agent 上报后重试");
        }
        Instant now = clock.instant();
        UUID controlId = Ids.uuidv7();
        Instant expiresAt = now.plus(CONTROL_TTL);
        // 节点可能立即拒单，先保存指令及目标节点，避免回执早于指令到达。
        controlRepository.insert(new AgentControlRecord(controlId, tenantId, projectId, hostId, nodeId, hostIp,
                normalizedAction, AgentControlRecord.STATUS_ISSUED, null, actor, now, expiresAt, null));
        try {
            nodeTaskChannel.agentControl(tenantId, projectId, nodeId, hostIp, normalizedAction, controlId,
                    now, expiresAt);
        } catch (BizException ex) {
            controlRepository.complete(tenantId, projectId, controlId, nodeId, hostIp, false,
                    ex.getMessage(), clock.instant());
            throw ex;
        }
        auditService.record(tenantId, actor, projectId, AuditActions.AGENT_CONTROL, hostId.toString(),
                Map.of("hostId", hostId.toString(), "nodeId", nodeId.toString(), "hostIp", hostIp,
                        "action", normalizedAction, "controlId", controlId.toString(),
                        "expiresAt", expiresAt.toString()));
        return new AgentControlResult(hostId, hostIp, normalizedAction, controlId.toString(),
                AgentControlRecord.STATUS_ISSUED, null, now, expiresAt, null);
    }

    /** 查询远程控制指令状态：未确认且已超过有效期返回 expired（不视为执行成功）。 */
    public AgentControlResult controlStatus(UUID tenantId, UUID projectId, UUID controlId) {
        if (controlId == null) {
            throw invalid("controlId", "不能为空");
        }
        AgentControlRecord record = controlRepository.find(tenantId, projectId, controlId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "控制指令不存在"));
        String status = record.status();
        if (AgentControlRecord.STATUS_ISSUED.equals(status) && clock.instant().isAfter(record.expiresAt())) {
            status = AgentControlRecord.STATUS_EXPIRED;
        }
        return new AgentControlResult(record.hostId(), record.hostIp(), record.action(), record.id().toString(),
                status, record.error(), record.issuedAt(), record.expiresAt(), record.completedAt());
    }

    /**
     * 记录 Agent 经采集节点回传的控制指令执行结果（幂等：仅 issued 状态的首个结果生效）。
     * 结果仅接受与指令采集节点、上报地址、租户、项目匹配的记录。
     */
    public boolean applyControlResult(UUID tenantId, UUID projectId, UUID nodeId, String controlId,
                                      String hostIp, boolean ok, String error) {
        if (nodeId == null || controlId == null || controlId.isBlank() || hostIp == null || hostIp.isBlank()) {
            return false;
        }
        UUID id;
        try {
            id = UUID.fromString(controlId.trim());
        } catch (IllegalArgumentException e) {
            return false;
        }
        Instant now = clock.instant();
        boolean updated = controlRepository.complete(tenantId, projectId, id, nodeId, hostIp.trim(),
                ok, error, now) > 0;
        if (!updated || !ok) {
            return updated;
        }
        controlRepository.find(tenantId, projectId, id).ifPresent(record -> {
            if ("stop".equals(record.action())) {
                hostSupportRepository.recordAgentControl(record, AgentStatus.STOPPED, now);
            } else if ("uninstall".equals(record.action())) {
                hostSupportRepository.recordAgentControl(record, AgentStatus.UNINSTALLED, now);
            }
        });
        return true;
    }

    public CreatedInstallToken createInstallToken(UUID tenantId, UUID projectId, UUID actor,
                                                  CreateTokenCommand command) {
        projectGuard.requireWritable(projectId);
        int maxUses = command == null || command.maxUses() == null ? DEFAULT_MAX_USES : command.maxUses();
        if (maxUses < 1 || maxUses > MAX_USES_LIMIT) {
            throw invalid("maxUses", "范围为 1 ~ " + MAX_USES_LIMIT);
        }
        String serverAddr = blankOrDefault(command == null ? null : command.serverAddr(), defaultServerAddr);
        String consoleUrl = stripTrailingSlash(
                blankOrDefault(command == null ? null : command.consoleUrl(), defaultConsoleUrl));
        if (serverAddr.isBlank()) {
            throw invalid("serverAddr", "请填写或配置 Agent 接入地址");
        }
        if (!SERVER_ADDR.matcher(serverAddr).matches()) {
            throw invalid("serverAddr", "格式不正确");
        }
        if (consoleUrl.isBlank()) {
            throw invalid("consoleUrl", "请填写或配置控制台地址");
        }
        if (!CONSOLE_URL.matcher(consoleUrl).matches()) {
            throw invalid("consoleUrl", "格式不正确");
        }
        boolean insecure = command == null || command.insecure() == null ? defaultInsecure : command.insecure();
        UUID nodeId = command == null ? null : command.nodeId();

        String plainToken = TokenDigests.randomToken();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(TOKEN_TTL);
        AgentInstallToken record = new AgentInstallToken(
                Ids.uuidv7(), tenantId, projectId, nodeId, maxUses, 0, expiresAt, actor, now);
        tokenRepository.insert(record, TokenDigests.sha256Hex(plainToken));

        String installCommand = "curl -fsSL " + (insecure ? "-k " : "") + consoleUrl
                + "/api/v1/public/agents/install.sh"
                + " | sudo bash -s -- --token " + plainToken
                + " --server " + serverAddr + " --console " + consoleUrl
                + (insecure ? " --insecure" : "");
        // 直接在管理员 PowerShell 中运行，避免嵌套 -Command 展开变量，令牌始终按字符串传入。
        // 校验使用临时文件 + Get-FileHash -LiteralPath（PowerShell 4.0 / Windows Server 2012 R2 可用），
        // 不使用 PowerShell 5.0 才提供的 Get-FileHash -InputStream；脚本字节仅含公开安装脚本。
        String installCommandWindows = consoleUrl.startsWith("https://")
                ? "& { $ErrorActionPreference='Stop';"
                + "[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12;"
                + "$r=Invoke-WebRequest -UseBasicParsing -MaximumRedirection 0 -TimeoutSec 30 -Uri '"
                + consoleUrl + "/api/v1/public/agents/install.ps1';"
                + "$h=$r.Headers['X-Content-SHA256'];if($h -is [array]){$h=$h[0]};"
                + "$b=$r.RawContentStream.ToArray();$f=[IO.Path]::GetTempFileName();"
                + "try{[IO.File]::WriteAllBytes($f,$b);"
                + "if((Get-FileHash -Algorithm SHA256 -LiteralPath $f).Hash -ne $h)"
                + "{throw 'Invalid installer digest'};"
                + "& ([scriptblock]::Create([Text.Encoding]::UTF8.GetString($b)))"
                + " -Token '" + plainToken + "' -Server '" + serverAddr + "' -Console '" + consoleUrl + "' }"
                + "finally{Remove-Item -LiteralPath $f -Force -ErrorAction SilentlyContinue} }"
                : "";

        auditService.record(tenantId, actor, projectId, AuditActions.AGENT_INSTALL_TOKEN,
                record.id().toString(), Map.of(
                        "nodeId", nodeId == null ? "" : nodeId.toString(),
                        "maxUses", maxUses,
                        "expiresAt", expiresAt.toString()));
        return new CreatedInstallToken(record.id(), plainToken, expiresAt, maxUses, serverAddr,
                installCommand, installCommandWindows);
    }

    public AgentDeployResult deploy(UUID tenantId, UUID projectId, UUID actor, DeployCommand command) {
        projectGuard.requireWritable(projectId);
        if (command == null) {
            throw invalid("body", "请求体不能为空");
        }
        if (command.nodeId() == null) {
            throw invalid("nodeId", "不能为空");
        }
        String method = command.method() == null || command.method().isBlank()
                ? "ssh" : command.method().trim().toLowerCase(Locale.ROOT);
        if (!DEPLOY_METHODS.contains(method)) {
            throw invalid("method", "取值为 ssh 或 winrm");
        }
        String alias = command.credentialAlias() == null ? "" : command.credentialAlias().trim();
        if (alias.isEmpty()) {
            throw invalid("credentialAlias", "不能为空");
        }
        validateCredential(tenantId, projectId, command.nodeId(), alias, method);

        List<String> targets = TargetResolver.resolve(command.targets());
        int concurrency = command.concurrency() == null ? CollectTaskOptions.DEFAULT_CONCURRENCY : command.concurrency();
        if (concurrency < 1 || concurrency > 200) {
            throw invalid("concurrency", "范围为 1 ~ 200");
        }
        boolean fallbackToAgentless = command.fallbackToAgentless() == null || command.fallbackToAgentless();
        List<CollectTaskJumpHost> jumpHosts = command.jumpHosts() == null ? List.of() : command.jumpHosts();
        for (int i = 0; i < jumpHosts.size(); i++) {
            validateJumpCredential(tenantId, projectId, command.nodeId(), jumpHosts.get(i), i);
        }

        // 根据项目内已知主机系统信息预先筛选 3.2.2 不支持的主机
        Map<String, KnownHost> knownMap = indexKnownHosts(hostSupportRepository.findByProject(tenantId, projectId));
        List<String> supported = new ArrayList<>();
        List<AgentDeployResult.SkippedTarget> skipped = new ArrayList<>();
        for (String target : targets) {
            KnownHost host = knownMap.get(target.trim().toLowerCase(Locale.ROOT));
            if (host != null) {
                AgentOsSupport.SupportResult check = AgentOsSupport.check(host.osName(), host.osVersion(), null);
                if (!check.supported()) {
                    skipped.add(new AgentDeployResult.SkippedTarget(
                            target, host.osName(), host.osVersion(), check.reason()));
                    continue;
                }
            }
            supported.add(target);
        }

        Instant now = clock.instant();
        UUID tokenId = null;
        Instant tokenExpiresAt = null;
        UUID deployTaskId = null;
        CollectTask agentTask = null;
        CollectTask fallbackTask = null;
        int agentlessFallbackCount = 0;
        if (!supported.isEmpty()) {
            String plainToken = TokenDigests.randomToken();
            tokenExpiresAt = now.plus(TOKEN_TTL);
            tokenId = Ids.uuidv7();
            AgentInstallToken token = new AgentInstallToken(
                    tokenId, tenantId, projectId, command.nodeId(),
                    Math.max(1, supported.size()), 0, tokenExpiresAt, actor, now);
            tokenRepository.insert(token, TokenDigests.sha256Hex(plainToken));

            CollectTaskOptions options = new CollectTaskOptions(
                    alias, jumpHosts, List.of("agent_install", "capabilities_probe"),
                    CollectTaskOptions.DEFAULT_PERF_DAYS, concurrency);
            agentTask = new CollectTask(
                    Ids.uuidv7(), tenantId, projectId, command.nodeId(),
                    "Agent 批量下发", "agent", supported, options,
                    CollectTaskStatus.PENDING, 0, List.of(), actor, null, now, now, null, null);
            deployTaskId = agentTask.id();
            try {
                persistAndDispatch(agentTask, plainToken);
            } catch (RuntimeException e) {
                tokenRepository.delete(tenantId, projectId, tokenId);
                throw e;
            }
        }

        if (fallbackToAgentless && !skipped.isEmpty()) {
            List<String> skippedTargets = skipped.stream().map(AgentDeployResult.SkippedTarget::target).toList();
            CollectTaskOptions options = new CollectTaskOptions(
                    alias, jumpHosts, List.of(), CollectTaskOptions.DEFAULT_PERF_DAYS, concurrency);
            fallbackTask = new CollectTask(
                    Ids.uuidv7(), tenantId, projectId, command.nodeId(),
                    "Agent 不支持系统回退无代理采集", method, skippedTargets, options,
                    CollectTaskStatus.PENDING, 0, List.of(), actor, null, now, now, null, null);
            try {
                persistAndDispatch(fallbackTask, null);
            } catch (RuntimeException e) {
                rollbackDispatched(tenantId, projectId, command.nodeId(), agentTask, tokenId);
                throw e;
            }
            agentlessFallbackCount = skippedTargets.size();
        }
        UUID agentlessTaskId = fallbackTask == null ? null : fallbackTask.id();

        int ebpfFallbackCount = hostSupportRepository.countFallbackHosts(tenantId, projectId, supported);

        auditService.record(tenantId, actor, projectId, AuditActions.AGENT_DEPLOY,
                deployTaskId != null ? deployTaskId.toString() : String.valueOf(agentlessTaskId),
                Map.of(
                        "nodeId", command.nodeId().toString(),
                        "supportedCount", supported.size(),
                        "unsupportedSkippedCount", skipped.size(),
                        "agentlessFallbackCount", agentlessFallbackCount,
                        "ebpfFallbackCount", ebpfFallbackCount));

        return new AgentDeployResult(deployTaskId, agentlessTaskId, tokenId, tokenExpiresAt,
                List.copyOf(supported), List.copyOf(skipped),
                skipped.size(), agentlessFallbackCount, ebpfFallbackCount);
    }

    /** 记录安装前 cma-agent --capabilities 探测结果，回退轮询时标记「依赖不完整」。 */
    public void recordCapabilities(UUID tenantId, UUID projectId, UUID hostId,
                                   String mode, boolean fallback, String fallbackReason) {
        hostSupportRepository.recordCapabilities(tenantId, projectId, hostId, mode, fallback, fallbackReason);
    }

    /** 节点上报的 Agent 安装结果（AgentInstallReport）。 */
    public record InstallReport(String taskId, String target, String action, String reason,
                                String osName, String osVersion, String arch,
                                String mode, boolean fallback, String fallbackReason, String agentVersion) {
    }

    /**
     * 处理节点经 AgentInstallBatch 上报的安装结果（T3-02）：
     * 1. installed：按目标解析主机并记录能力（回退轮询标记「依赖不完整」）；
     * 2. skipped_agentless：自动为不支持系统创建无代理采集回退任务并计数。
     */
    public void applyInstallReports(UUID tenantId, UUID projectId, UUID nodeId, List<InstallReport> reports) {
        projectGuard.requireWritable(projectId);
        if (reports == null || reports.isEmpty()) {
            return;
        }
        List<String> skippedTargets = new ArrayList<>();
        String sourceTaskId = null;
        for (InstallReport report : reports) {
            if (report == null || report.target() == null || report.target().isBlank()) {
                continue;
            }
            if ("installed".equals(report.action())) {
                hostSupportRepository.findHostIdByTarget(tenantId, projectId, report.target())
                        .ifPresent(hostId -> recordCapabilities(tenantId, projectId, hostId,
                                report.mode(), report.fallback(), report.fallbackReason()));
            } else if ("skipped_agentless".equals(report.action())) {
                skippedTargets.add(report.target().trim());
                if (sourceTaskId == null) {
                    sourceTaskId = report.taskId();
                }
            }
        }
        if (!skippedTargets.isEmpty()) {
            try {
                runFallbackCreation(tenantId, projectId, nodeId, sourceTaskId, skippedTargets);
            } catch (RuntimeException e) {
                // 回退任务创建在独立事务（REQUIRES_NEW）中执行，失败只回滚该事务，不会把节点上报
                // 所在的 NodeRegistryService.accept 事务标记为 rollback-only，也不是把异常抛回节点
                // gRPC 流：批次仍正常 Ack，节点上传队列不会被毒消息阻塞。
                recordFallbackFailure(tenantId, projectId, sourceTaskId, skippedTargets.size(), e);
            }
        }
    }

    private void runFallbackCreation(UUID tenantId, UUID projectId, UUID nodeId,
                                     String sourceTaskId, List<String> targets) {
        if (fallbackTx == null) {
            createRuntimeAgentlessFallback(tenantId, projectId, nodeId, sourceTaskId, targets);
            return;
        }
        fallbackTx.executeWithoutResult(status ->
                createRuntimeAgentlessFallback(tenantId, projectId, nodeId, sourceTaskId, targets));
    }

    private void recordFallbackFailure(UUID tenantId, UUID projectId, String sourceTaskId,
                                       int skippedCount, RuntimeException failure) {
        log.warn("agent install: create agentless fallback failed for task {} ({} targets): {}",
                sourceTaskId, skippedCount, failure.getMessage());
        if (sourceTaskId == null || sourceTaskId.isBlank()) {
            return;
        }
        try {
            taskRepository.find(tenantId, projectId, UUID.fromString(sourceTaskId)).ifPresent(source ->
                    auditService.record(tenantId, source.createdBy(), projectId, AuditActions.AGENT_DEPLOY,
                            sourceTaskId, Map.of(
                                    "autoFallback", true,
                                    "result", "failed",
                                    "unsupportedSkippedCount", skippedCount,
                                    "reason", failure.getMessage() == null
                                            ? "fallback task creation failed" : failure.getMessage())));
        } catch (RuntimeException ignored) {
            // 审计与告警失败不影响上报批次确认
        }
    }

    private void createRuntimeAgentlessFallback(UUID tenantId, UUID projectId, UUID nodeId,
                                                String sourceTaskId, List<String> targets) {
        CollectTask source = null;
        if (sourceTaskId != null && !sourceTaskId.isBlank()) {
            try {
                source = taskRepository.find(tenantId, projectId, UUID.fromString(sourceTaskId)).orElse(null);
            } catch (IllegalArgumentException ignored) {
                source = null;
            }
        }
        if (source == null) {
            return;
        }
        CollectTaskOptions opts = source.options();
        String fallbackMethod = credentialRepository.find(tenantId, projectId, opts.credentialAlias())
                .map(meta -> meta.type() == CredentialType.WINRM_PASSWORD ? "winrm" : "ssh")
                .orElse(null);
        if (fallbackMethod == null) {
            return;
        }
        List<CollectTaskJumpHost> jumps = "ssh".equals(fallbackMethod) ? opts.jumpHosts() : List.of();
        Instant now = clock.instant();
        CollectTaskOptions fallbackOpts = new CollectTaskOptions(
                opts.credentialAlias(), jumps, List.of(), opts.perfDays(), opts.concurrency());
        CollectTask fallback = new CollectTask(
                Ids.uuidv7(), tenantId, projectId, nodeId,
                "Agent 不支持系统回退无代理采集", fallbackMethod, targets, fallbackOpts,
                CollectTaskStatus.PENDING, 0, List.of(), source.createdBy(), null, now, now, null, null);
        persistAndDispatch(fallback, null);
        auditService.record(tenantId, source.createdBy(), projectId, AuditActions.AGENT_DEPLOY,
                fallback.id().toString(), Map.of(
                        "autoFallback", true,
                        "sourceTaskId", sourceTaskId == null ? "" : sourceTaskId,
                        "unsupportedSkippedCount", targets.size()));
    }

    private void rollbackDispatched(UUID tenantId, UUID projectId, UUID nodeId,
                                    CollectTask agentTask, UUID tokenId) {
        if (agentTask != null) {
            try {
                nodeTaskChannel.cancel(tenantId, projectId, nodeId, agentTask.id().toString());
            } catch (RuntimeException ignored) {
                // 回滚尽力而为：任务可能尚未开始或节点已断开
            }
            taskRepository.delete(tenantId, projectId, agentTask.id());
        }
        if (tokenId != null) {
            tokenRepository.delete(tenantId, projectId, tokenId);
        }
    }

    private void persistAndDispatch(CollectTask task, String installToken) {
        taskRepository.insert(task);
        try {
            CollectTaskOptions opts = task.options();
            nodeTaskChannel.dispatch(task.tenantId(), task.projectId(), task.nodeId(), new CollectTaskDispatch(
                    task.id().toString(), task.projectId().toString(), task.method(), task.targets(),
                    opts.credentialAlias(), opts.jumpHosts(), opts.items(), opts.perfDays(),
                    opts.concurrency(), task.createdBy().toString(), installToken, false));
        } catch (RuntimeException e) {
            taskRepository.delete(task.tenantId(), task.projectId(), task.id());
            throw e;
        }
    }

    private void validateCredential(UUID tenantId, UUID projectId, UUID nodeId, String alias, String method) {
        CredentialMetadata metadata = credentialRepository.find(tenantId, projectId, alias)
                .orElseThrow(() -> invalid("credentialAlias", "凭据不存在"));
        if (!metadata.nodeId().equals(nodeId)) {
            throw invalid("credentialAlias", "凭据不在所选节点上");
        }
        if (metadata.autoDelete()) {
            throw invalid("credentialAlias", RETAINED_CREDENTIAL_MESSAGE);
        }
        if ("ssh".equals(method)
                && metadata.type() != CredentialType.SSH_PASSWORD && metadata.type() != CredentialType.SSH_KEY) {
            throw invalid("credentialAlias", "SSH 通道需使用 SSH 凭据");
        }
        if ("winrm".equals(method) && metadata.type() != CredentialType.WINRM_PASSWORD) {
            throw invalid("credentialAlias", "WinRM 通道需使用 winrm_password 凭据");
        }
    }

    /** 跳板机凭据同样用于可能的无代理回退任务，自动删除型会造成同一别名并发占用冲突，前置拒绝。 */
    private void validateJumpCredential(UUID tenantId, UUID projectId, UUID nodeId,
                                        CollectTaskJumpHost jump, int index) {
        String field = "jumpHosts[" + index + "].credentialAlias";
        String alias = jump == null || jump.credentialAlias() == null ? "" : jump.credentialAlias().trim();
        if (alias.isEmpty()) {
            throw invalid(field, "不能为空");
        }
        CredentialMetadata metadata = credentialRepository.find(tenantId, projectId, alias)
                .orElseThrow(() -> invalid(field, "凭据不存在"));
        if (!metadata.nodeId().equals(nodeId)) {
            throw invalid(field, "凭据不在所选节点上");
        }
        if (metadata.autoDelete()) {
            throw invalid(field, RETAINED_CREDENTIAL_MESSAGE);
        }
    }

    private static Map<String, KnownHost> indexKnownHosts(List<KnownHost> hosts) {
        Map<String, KnownHost> map = new HashMap<>();
        for (KnownHost h : hosts) {
            if (h.ip() != null && !h.ip().isBlank()) {
                map.put(h.ip().trim().toLowerCase(Locale.ROOT), h);
            }
            if (h.hostname() != null && !h.hostname().isBlank()) {
                map.put(h.hostname().trim().toLowerCase(Locale.ROOT), h);
            }
            for (String publicIp : h.publicIps()) {
                if (publicIp != null && !publicIp.isBlank()) {
                    map.put(publicIp.trim().toLowerCase(Locale.ROOT), h);
                }
            }
        }
        return map;
    }

    private static String blankOrDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String stripTrailingSlash(String url) {
        String s = url;
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static BizException invalid(String field, String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message, List.of(new FieldViolation(field, message)));
    }
}
