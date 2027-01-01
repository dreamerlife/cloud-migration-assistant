package com.cma.platform.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 审计日志展示投影：把存储的操作人、对象与详情转换为产品级中文描述。
 * 原始字段保持不变以便追溯；名称解析经 {@link AuditDirectory} 按页批量只读完成，不回退展示原始标识。
 */
@Component
public class AuditLogPresenter {

    private static final String UNKNOWN_ACTION = "其他操作";
    private static final String UNKNOWN_ACTOR = "未知操作人";

    private static final Map<String, String> ACTION_LABELS = Map.ofEntries(
            Map.entry(AuditActions.LOGIN_SUCCESS, "登录成功"),
            Map.entry(AuditActions.LOGIN_FAILED, "登录失败"),
            Map.entry(AuditActions.INVITATION_ACCEPTED, "接受邀请"),
            Map.entry(AuditActions.PROJECT_CREATE, "创建项目"),
            Map.entry(AuditActions.PROJECT_UPDATE, "修改项目"),
            Map.entry(AuditActions.PROJECT_ARCHIVE, "归档项目"),
            Map.entry(AuditActions.PROJECT_UNARCHIVE, "恢复项目"),
            Map.entry(AuditActions.MEMBER_INVITE, "邀请成员"),
            Map.entry(AuditActions.MEMBER_ROLE_CHANGE, "变更角色"),
            Map.entry(AuditActions.MEMBER_REMOVE, "移除成员"),
            Map.entry(AuditActions.CREDENTIAL_USE, "使用凭据"),
            Map.entry(AuditActions.AGENT_INSTALL_TOKEN, "生成安装令牌"),
            Map.entry(AuditActions.AGENT_DEPLOY, "部署 Agent"),
            Map.entry(AuditActions.AGENT_CONTROL, "控制 Agent"),
            Map.entry(AuditActions.CLOUD_SYNC, "云资源同步"),
            Map.entry(AuditActions.CLOUD_SYNC_RECONCILE, "同步清理"),
            Map.entry(AuditActions.COLLECT_TASK_RETRY, "重试采集"),
            Map.entry(AuditActions.COLLECT_TASK_DELETE, "删除采集任务"),
            Map.entry(AuditActions.TENANT_CREATE, "创建租户"),
            Map.entry(AuditActions.TENANT_ADMIN_ASSIGN, "设置租户管理员"),
            Map.entry(AuditActions.ACCOUNT_CREATE, "开通账号"),
            Map.entry(AuditActions.ACTIVATION_RESEND, "重发激活"),
            Map.entry(AuditActions.ACCOUNT_ACTIVATED, "账号激活"),
            Map.entry(AuditActions.PLATFORM_ADMIN_BOOTSTRAP, "平台管理员初始化"),
            Map.entry(AuditActions.INVENTORY_IMPORT, "导入比对"),
            Map.entry(AuditActions.INVENTORY_IMPORT_APPLY, "合并清单"),
            Map.entry(AuditActions.COLLECT_COMMAND, "执行采集命令"),
            Map.entry(AuditActions.SAMPLING_START, "启动采样"),
            Map.entry(AuditActions.SAMPLING_RENEW, "续期采样"),
            Map.entry(AuditActions.SAMPLING_STOP, "停止采样"),
            Map.entry(AuditActions.SAMPLING_FAILED, "采样失败"),
            Map.entry(AuditActions.SAMPLING_TAKEOVER, "接管采样"),
            Map.entry(AuditActions.ADJUST, "调整"),
            Map.entry(AuditActions.FREEZE, "定版"),
            Map.entry(AuditActions.EXPORT, "导出"),
            Map.entry(AuditActions.MODEL_CALL, "模型调用"));

    private static final Map<String, String> ROLE_LABELS = Map.of(
            "ENGINEER", "交付工程师", "ARCHITECT", "迁移架构师", "PM", "项目经理", "CUSTOMER", "客户");

    private static final Map<String, String> CLOUD_LABELS = Map.of(
            "aliyun", "阿里云", "huawei", "华为云", "tencent", "腾讯云", "ctyun", "天翼云");

    private static final JsonNode REGIONS = loadRegions();

    private static JsonNode loadRegions() {
        try (InputStream input = new ClassPathResource("cloud-regions.json").getInputStream()) {
            return new ObjectMapper().readTree(input);
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取云地域名称", e);
        }
    }

    private static final Map<String, String> ADMIN_LEVEL_LABELS = Map.of(
            "PLATFORM_ADMIN", "平台管理员", "TENANT_ADMIN", "租户管理员", "NONE", "普通账号");

    private static final Map<String, String> METHOD_LABELS = Map.of(
            "ssh", "SSH", "winrm", "WinRM", "agent", "Agent", "cloud_api", "云 API");

    private static final Map<String, String> CREDENTIAL_TYPE_LABELS = Map.of(
            "ssh_password", "SSH 密码", "ssh_key", "SSH 私钥",
            "winrm_password", "WinRM 密码", "cloud_ak_sk", "云 API 只读 AK");

    private static final Map<String, String> COMMAND_RESULT_LABELS = Map.of(
            "ok", "成功", "denied", "已拒绝", "error", "失败", "timeout", "超时");

    private static final Map<String, String> LOGIN_RESULT_LABELS = Map.of(
            "bad-credentials", "账号或密码错误", "locked", "账号已锁定");

    private static final Map<String, String> CREDENTIAL_ACTION_LABELS = Map.of(
            "store", "新增或更新凭据", "delete", "删除凭据", "auto_delete", "任务结束后自动删除凭据");

    private static final Map<String, String> CONTROL_ACTION_LABELS = Map.of(
            "stop", "停止采集", "uninstall", "卸载 Agent");

    private static final Map<String, String> STOP_REASON_LABELS = Map.of(
            "manual", "手动停止", "project_archived", "项目归档", "agent_takeover", "Agent 接管采样");

    private static final Map<String, String> SAMPLING_REASON_LABELS = Map.ofEntries(
            Map.entry("authorization_expired", "授权已过期"),
            Map.entry("credential_invalid", "凭据无效"),
            Map.entry("credential_version_mismatch", "凭据已变更"),
            Map.entry("os_unsupported", "系统不支持"),
            Map.entry("network_unreachable", "网络不可达"),
            Map.entry("connect_timeout", "连接超时"),
            Map.entry("timeout", "采样超时"),
            Map.entry("permission_denied", "权限不足"),
            Map.entry("winrm_disabled", "WinRM 未开启"),
            Map.entry("no_metrics", "未获取到指标"),
            Map.entry("sample_failed", "采样失败"),
            Map.entry("capacity_exceeded", "节点容量不足"),
            Map.entry("agent_takeover", "Agent 接管采样"),
            Map.entry("already_sampling", "已有采样作业"),
            Map.entry("binding_missing", "未绑定主机"),
            Map.entry("cancelled", "已取消"),
            Map.entry("opener_unavailable", "采样组件不可用"),
            Map.entry("unsupported_method", "采样方式不支持"),
            Map.entry("unknown", "未知错误"));

    private static final Set<String> USER_TARGET_ACTIONS = Set.of(
            AuditActions.MEMBER_ROLE_CHANGE, AuditActions.MEMBER_REMOVE, AuditActions.ACCOUNT_CREATE,
            AuditActions.TENANT_ADMIN_ASSIGN, AuditActions.ACTIVATION_RESEND);

    private static final Set<String> TASK_TARGET_ACTIONS = Set.of(
            AuditActions.COLLECT_TASK_RETRY, AuditActions.COLLECT_TASK_DELETE, AuditActions.CLOUD_SYNC,
            AuditActions.AGENT_DEPLOY);

    private final AuditDirectory directory;

    public AuditLogPresenter(AuditDirectory directory) {
        this.directory = directory;
    }

    /** 按页批量投影：一次收集本页所有标识，再调用各域批量只读接口解析名称。 */
    public List<AuditLogRecord> present(UUID tenantId, UUID projectId, List<AuditLogEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        Lookups lookups = lookup(tenantId, projectId, entries);
        List<AuditLogRecord> out = new ArrayList<>(entries.size());
        for (AuditLogEntry entry : entries) {
            String actionLabel = ACTION_LABELS.getOrDefault(entry.action(), UNKNOWN_ACTION);
            out.add(new AuditLogRecord(entry.id(), entry.projectId(), entry.createdAt(),
                    entry.action(), actionLabel, entry.actor(), actorLabel(entry.actor(), lookups),
                    entry.target(), targetLabel(entry, lookups), entry.detail(), detailSummary(entry, lookups)));
        }
        return out;
    }

    private Lookups lookup(UUID tenantId, UUID projectId, List<AuditLogEntry> entries) {
        Set<UUID> actorIds = new LinkedHashSet<>();
        Set<UUID> userTargetIds = new LinkedHashSet<>();
        Set<UUID> nodeIds = new LinkedHashSet<>();
        Set<UUID> taskIds = new LinkedHashSet<>();
        Set<UUID> hostIds = new LinkedHashSet<>();
        for (AuditLogEntry entry : entries) {
            UUID actorId = uuid(entry.actor());
            if (actorId != null) {
                actorIds.add(actorId);
            }
            UUID targetId = uuid(entry.target());
            if (targetId != null) {
                if (USER_TARGET_ACTIONS.contains(entry.action())) {
                    userTargetIds.add(targetId);
                }
                if (TASK_TARGET_ACTIONS.contains(entry.action())) {
                    taskIds.add(targetId);
                }
                if (AuditActions.AGENT_CONTROL.equals(entry.action())) {
                    hostIds.add(targetId);
                }
                if (AuditActions.SAMPLING_STOP.equals(entry.action()) && text(entry.detail(), "count") != null) {
                    taskIds.add(targetId);
                }
            }
            JsonNode detail = entry.detail();
            addUuid(detail, "nodeId", nodeIds);
            addUuid(detail, "taskId", taskIds);
            addUuid(detail, "retryOf", taskIds);
            addUuid(detail, "sourceTaskId", taskIds);
            addUuid(detail, "hostId", hostIds);
        }
        Set<UUID> userIds = new LinkedHashSet<>(actorIds);
        userIds.addAll(userTargetIds);
        Set<UUID> nodeCandidates = new LinkedHashSet<>(actorIds);
        nodeCandidates.addAll(nodeIds);
        Map<UUID, String> userNames = tenantId == null ? Map.of()
                : safe(directory.userNames(tenantId, userIds));
        Map<UUID, String> nodeNames = tenantId == null ? Map.of()
                : safe(directory.nodeNames(tenantId, nodeCandidates));
        Map<UUID, String> taskNames = tenantId == null || projectId == null ? Map.of()
                : safe(directory.taskNames(tenantId, projectId, taskIds));
        Map<UUID, String> hostNames = tenantId == null || projectId == null ? Map.of()
                : safe(directory.hostNames(tenantId, projectId, hostIds));
        return new Lookups(userNames, nodeNames, taskNames, hostNames);
    }

    private String actorLabel(String actor, Lookups lookups) {
        UUID id = uuid(actor);
        if (id == null) {
            return UNKNOWN_ACTOR;
        }
        String nodeName = lookups.nodeNames().get(id);
        if (nodeName != null && !nodeName.isBlank()) {
            return "节点 " + nodeName;
        }
        String userName = lookups.userNames().get(id);
        return userName != null && !userName.isBlank() ? userName : UNKNOWN_ACTOR;
    }

    private String targetLabel(AuditLogEntry entry, Lookups lookups) {
        String action = entry.action();
        String target = entry.target();
        JsonNode detail = entry.detail();
        UUID targetId = uuid(target);
        if (USER_TARGET_ACTIONS.contains(action)) {
            return userNameOr(targetId, detail, lookups);
        }
        if (TASK_TARGET_ACTIONS.contains(action)) {
            String name = targetId == null ? null : lookups.taskNames().get(targetId);
            if (name != null && !name.isBlank()) {
                return name;
            }
            String nameInDetail = text(detail, "name");
            return nameInDetail != null ? nameInDetail : "已删除的采集任务";
        }
        return switch (action) {
            case AuditActions.AGENT_CONTROL -> {
                String name = targetId == null ? null : lookups.hostNames().get(targetId);
                if (name != null && !name.isBlank()) {
                    yield "主机 " + name;
                }
                String ip = text(detail, "hostIp");
                yield ip != null ? "主机 " + ip : "主机";
            }
            case AuditActions.AGENT_INSTALL_TOKEN -> "Agent 安装令牌";
            case AuditActions.SAMPLING_START, AuditActions.SAMPLING_RENEW -> samplingTaskTarget(detail, lookups);
            case AuditActions.SAMPLING_FAILED -> "主机 " + hostName(detail, lookups);
            case AuditActions.SAMPLING_STOP -> samplingStopTarget(entry, lookups);
            case AuditActions.SAMPLING_TAKEOVER -> {
                String host = text(detail, "target");
                yield host != null ? "主机 " + host : "主机";
            }
            case AuditActions.TENANT_CREATE -> {
                String name = text(detail, "name");
                yield name != null ? name : "租户";
            }
            case AuditActions.EXPORT -> "审计日志";
            case AuditActions.INVENTORY_IMPORT, AuditActions.INVENTORY_IMPORT_APPLY -> {
                String filename = text(detail, "filename");
                yield filename != null ? "资产清单 " + filename : "资产清单";
            }
            case AuditActions.CLOUD_SYNC_RECONCILE -> providerRegionLabel(target, null);
            default -> readableTarget(target);
        };
    }

    private String samplingTaskTarget(JsonNode detail, Lookups lookups) {
        UUID taskId = uuid(text(detail, "taskId"));
        String name = taskId == null ? null : lookups.taskNames().get(taskId);
        return name != null && !name.isBlank() ? "采集任务 " + name : "性能采样作业";
    }

    private String samplingStopTarget(AuditLogEntry entry, Lookups lookups) {
        JsonNode detail = entry.detail();
        if (text(detail, "count") != null) {
            UUID taskId = uuid(entry.target());
            String name = taskId == null ? null : lookups.taskNames().get(taskId);
            return name != null && !name.isBlank() ? "采集任务 " + name : "采集任务";
        }
        if ("project_archived".equals(text(detail, "reason"))) {
            return "当前项目";
        }
        return "主机 " + hostName(detail, lookups);
    }

    private String detailSummary(AuditLogEntry entry, Lookups lookups) {
        JsonNode detail = entry.detail();
        String action = entry.action();
        if (detail == null || detail.isNull() || detail.isEmpty()) {
            return "";
        }
        return switch (action) {
            case AuditActions.LOGIN_FAILED -> {
                String result = text(detail, "result");
                String label = result == null ? null : LOGIN_RESULT_LABELS.get(result);
                yield label == null ? "" : "原因：" + label;
            }
            case AuditActions.INVITATION_ACCEPTED -> "角色：" + roleList(detail, "role");
            case AuditActions.ACCOUNT_ACTIVATED -> "身份：" + label(detail, "adminLevel", ADMIN_LEVEL_LABELS);
            case AuditActions.ACCOUNT_CREATE -> join(List.of(
                    "邮箱：" + orDash(text(detail, "email")),
                    "身份：" + label(detail, "adminLevel", ADMIN_LEVEL_LABELS)));
            case AuditActions.TENANT_ADMIN_ASSIGN -> join(List.of(
                    "邮箱：" + orDash(text(detail, "email")),
                    "账号：" + (flag(detail, "existing") ? "已有账号" : "新建账号")));
            case AuditActions.PROJECT_CREATE, AuditActions.PROJECT_UPDATE -> join(List.of(
                    "客户：" + orDash(text(detail, "customer")),
                    "目标云：" + codeList(detail, "clouds", CLOUD_LABELS)));
            case AuditActions.PROJECT_ARCHIVE -> join(List.of(
                    "停止采集任务 " + number(detail, "stoppedTasks") + " 个",
                    "停止采样 " + number(detail, "stoppedSampling") + " 项"));
            case AuditActions.MEMBER_INVITE -> join(List.of(
                    "角色：" + codeList(detail, "roles", ROLE_LABELS),
                    "新建账号：" + (flag(detail, "newAccount") ? "是" : "否")));
            case AuditActions.MEMBER_ROLE_CHANGE -> "角色：" + codeList(detail, "from", ROLE_LABELS)
                    + " → " + codeList(detail, "to", ROLE_LABELS);
            case AuditActions.MEMBER_REMOVE -> "原角色：" + codeList(detail, "roles", ROLE_LABELS);
            case AuditActions.CREDENTIAL_USE -> credentialSummary(detail, lookups);
            case AuditActions.AGENT_INSTALL_TOKEN -> join(List.of(
                    "采集节点：" + nodeName(detail, lookups),
                    "可用次数：" + number(detail, "maxUses")));
            case AuditActions.AGENT_DEPLOY -> agentDeploySummary(detail, lookups);
            case AuditActions.AGENT_CONTROL -> join(List.of(
                    "操作：" + label(detail, "action", CONTROL_ACTION_LABELS),
                    "主机 IP：" + orDash(text(detail, "hostIp"))));
            case AuditActions.CLOUD_SYNC -> join(List.of(
                    cloudRegionSummary(detail),
                    "性能周期：" + number(detail, "perfDays") + " 天",
                    "采集节点：" + nodeName(detail, lookups),
                    text(detail, "sourceTaskId") != null ? "原任务：" + taskName(detail, "sourceTaskId", lookups) : ""));
            case AuditActions.CLOUD_SYNC_RECONCILE -> join(List.of(
                    "任务：" + taskName(detail, "taskId", lookups),
                    "删除主机 " + number(detail, "deletedHosts") + " 台",
                    detail.has("retainedHosts") ? "保留主机 " + number(detail, "retainedHosts") + " 台" : "",
                    "删除资源 " + number(detail, "deletedResources") + " 项"));
            case AuditActions.COLLECT_TASK_RETRY -> join(List.of(
                    "原任务：" + taskName(detail, "retryOf", lookups),
                    "重试目标 " + number(detail, "targetCount") + " 台",
                    flag(detail, "credentialChanged") ? "已更换凭据" : ""));
            case AuditActions.COLLECT_TASK_DELETE -> "任务名称：" + orDash(text(detail, "name"));
            case AuditActions.COLLECT_COMMAND -> collectCommandSummary(detail, lookups);
            case AuditActions.SAMPLING_START -> join(List.of(
                    "任务：" + taskName(detail, "taskId", lookups),
                    "主机：" + orDash(text(detail, "target")),
                    "方式：" + codeLabel(text(detail, "method"), METHOD_LABELS),
                    "周期：" + number(detail, "days") + " 天"));
            case AuditActions.SAMPLING_RENEW -> join(List.of(
                    "任务：" + taskName(detail, "taskId", lookups),
                    "授权次数：" + number(detail, "revision")));
            case AuditActions.SAMPLING_STOP -> samplingStopSummary(detail, lookups);
            case AuditActions.SAMPLING_FAILED -> join(List.of(
                    "主机：" + hostName(detail, lookups),
                    "失败原因：" + samplingReason(text(detail, "reason"))));
            case AuditActions.SAMPLING_TAKEOVER -> "原因：Agent 接管采样";
            case AuditActions.INVENTORY_IMPORT -> join(List.of(
                    "文件：" + orDash(text(detail, "filename")),
                    "主机 " + number(detail, "rows") + " 行，对象存储桶 " + number(detail, "buckets") + " 行",
                    "匹配 " + number(detail, "matched") + "、未采集 " + number(detail, "uncollected")
                            + "、清单外 " + number(detail, "extra") + "、冲突 " + number(detail, "conflict")));
            case AuditActions.INVENTORY_IMPORT_APPLY -> join(List.of(
                    "新增主机 " + number(detail, "createdHosts") + " 台",
                    "标记清单外 " + number(detail, "flaggedExtra") + " 台",
                    "解决冲突 " + number(detail, "resolvedConflicts") + " 项",
                    "导入对象存储桶 " + number(detail, "importedBuckets") + " 个"));
            case AuditActions.EXPORT -> {
                String filter = text(detail, "action");
                yield filter == null ? "" : "导出筛选：" + ACTION_LABELS.getOrDefault(filter, UNKNOWN_ACTION);
            }
            default -> "";
        };
    }

    private String credentialSummary(JsonNode detail, Lookups lookups) {
        String action = text(detail, "action");
        String actionLabel = action == null ? "使用凭据" : CREDENTIAL_ACTION_LABELS.getOrDefault(action, "使用凭据");
        if ("failed".equals(text(detail, "result"))) {
            return "凭据删除失败";
        }
        return join(List.of(actionLabel,
                "类型：" + codeLabel(text(detail, "type"), CREDENTIAL_TYPE_LABELS),
                "节点：" + nodeName(detail, lookups),
                flag(detail, "autoDelete") ? "任务结束后自动删除" : ""));
    }

    private String agentDeploySummary(JsonNode detail, Lookups lookups) {
        if (flag(detail, "autoFallback")) {
            if ("failed".equals(text(detail, "result"))) {
                return "回退任务创建失败；跳过 " + number(detail, "unsupportedSkippedCount") + " 台";
            }
            return "自动回退无代理采集；跳过 " + number(detail, "unsupportedSkippedCount") + " 台";
        }
        return join(List.of(
                "采集节点：" + nodeName(detail, lookups),
                "支持 " + number(detail, "supportedCount") + " 台",
                "跳过 " + number(detail, "unsupportedSkippedCount") + " 台",
                "无代理回退 " + number(detail, "agentlessFallbackCount") + " 台",
                "能力回退 " + number(detail, "ebpfFallbackCount") + " 台"));
    }

    private String collectCommandSummary(JsonNode detail, Lookups lookups) {
        String result = text(detail, "result");
        String resultLabel = result == null ? "未知" : COMMAND_RESULT_LABELS.getOrDefault(result, "未知");
        return join(List.of(
                "命令：" + orDash(text(detail, "command")),
                "结果：" + resultLabel,
                "节点：" + nodeName(detail, lookups),
                "任务：" + taskName(detail, "taskId", lookups)));
    }

    private String samplingStopSummary(JsonNode detail, Lookups lookups) {
        String count = text(detail, "count");
        if (count != null) {
            String reason = text(detail, "reason");
            String prefix = "project_archived".equals(reason) ? "项目归档，" : "";
            return prefix + "停止 " + number(detail, "count") + " 个采样作业";
        }
        return join(List.of(
                "主机：" + hostName(detail, lookups),
                "停止原因：" + label(detail, "reason", STOP_REASON_LABELS)));
    }

    private String userNameOr(UUID userId, JsonNode detail, Lookups lookups) {
        String name = userId == null ? null : lookups.userNames().get(userId);
        if (name != null && !name.isBlank()) {
            return name;
        }
        String email = text(detail, "email");
        return email != null ? email : "已移除成员";
    }

    private String hostName(JsonNode detail, Lookups lookups) {
        UUID hostId = uuid(text(detail, "hostId"));
        String name = hostId == null ? null : lookups.hostNames().get(hostId);
        if (name != null && !name.isBlank()) {
            return name;
        }
        String target = text(detail, "target");
        return target != null ? target : "—";
    }

    private String nodeName(JsonNode detail, Lookups lookups) {
        UUID nodeId = uuid(text(detail, "nodeId"));
        String name = nodeId == null ? null : lookups.nodeNames().get(nodeId);
        return name != null && !name.isBlank() ? name : "—";
    }

    private String taskName(JsonNode detail, String field, Lookups lookups) {
        UUID taskId = uuid(text(detail, field));
        String name = taskId == null ? null : lookups.taskNames().get(taskId);
        if (name != null && !name.isBlank()) {
            return name;
        }
        return taskId == null ? "—" : "已删除的采集任务";
    }

    private static String cloudRegionSummary(JsonNode detail) {
        String provider = text(detail, "provider");
        String regions = text(detail, "regions");
        if (regions == null) {
            return "厂商：" + codeLabel(provider, CLOUD_LABELS);
        }
        List<String> labels = new ArrayList<>();
        for (String region : regions.split(",")) {
            if (!region.isBlank()) {
                labels.add(providerRegionLabel(region.trim(), provider));
            }
        }
        return "地域：" + String.join("、", labels);
    }

    // 同步审计包含 provider:region，历史记录也可能单独存储地域编码。
    private static String providerRegionLabel(String target, String defaultProvider) {
        if (target == null || target.isBlank()) {
            return "云资源";
        }
        int idx = target.indexOf(':');
        String provider = idx < 0 ? defaultProvider : target.substring(0, idx).trim();
        String code = target.substring(idx + 1).trim();
        if (provider == null || provider.isBlank()) {
            return code;
        }
        String name = CLOUD_LABELS.getOrDefault(provider, provider);
        if (code.isEmpty()) {
            return name;
        }
        String label = REGIONS.path(provider).path(code).asText(
                REGIONS.path("displayOnly").path(provider).path(code).asText(code));
        return name + " · " + label;
    }

    private String readableTarget(String target) {
        if (target == null || target.isBlank() || uuid(target) != null) {
            return "—";
        }
        return target;
    }

    private static String codeList(JsonNode detail, String field, Map<String, String> labels) {
        JsonNode node = detail == null ? null : detail.path(field);
        if (node == null || node.isMissingNode() || node.isNull()) {
            return "—";
        }
        List<String> values = new ArrayList<>();
        if (node.isArray()) {
            for (JsonNode item : node) {
                values.add(codeLabel(item.asText(""), labels));
            }
        } else {
            values.add(codeLabel(node.asText(""), labels));
        }
        return values.isEmpty() ? "—" : String.join("、", values);
    }

    private static String roleList(JsonNode detail, String field) {
        return codeList(detail, field, ROLE_LABELS);
    }

    private static String label(JsonNode detail, String field, Map<String, String> labels) {
        String code = text(detail, field);
        if (code == null) {
            return "—";
        }
        return labels.getOrDefault(code, "其他");
    }

    private static String codeLabel(String code, Map<String, String> labels) {
        if (code == null || code.isBlank()) {
            return "—";
        }
        return labels.getOrDefault(code, "其他");
    }

    private static String samplingReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "—";
        }
        return SAMPLING_REASON_LABELS.getOrDefault(reason, "其他原因");
    }

    private static String join(List<String> parts) {
        List<String> kept = new ArrayList<>();
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                kept.add(part);
            }
        }
        return String.join("；", kept);
    }

    private static String orDash(String value) {
        return value == null || value.isBlank() ? "—" : value;
    }

    private static String text(JsonNode detail, String field) {
        if (detail == null || detail.isNull()) {
            return null;
        }
        JsonNode node = detail.path(field);
        if (node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asText("");
        return value.isBlank() ? null : value;
    }

    private static int number(JsonNode detail, String field) {
        JsonNode node = detail == null ? null : detail.path(field);
        return node == null || node.isMissingNode() || node.isNull() ? 0 : node.asInt(0);
    }

    private static boolean flag(JsonNode detail, String field) {
        return detail != null && detail.path(field).asBoolean(false);
    }

    private static void addUuid(JsonNode detail, String field, Set<UUID> target) {
        UUID id = uuid(text(detail, field));
        if (id != null) {
            target.add(id);
        }
    }

    private static UUID uuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static Map<UUID, String> safe(Map<UUID, String> value) {
        return value == null ? Map.of() : value;
    }

    private record Lookups(Map<UUID, String> userNames, Map<UUID, String> nodeNames,
                           Map<UUID, String> taskNames, Map<UUID, String> hostNames) {
    }
}