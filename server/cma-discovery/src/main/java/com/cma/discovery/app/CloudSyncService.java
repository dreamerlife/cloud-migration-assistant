package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.CustomerScope;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.common.Ids;
import com.cma.discovery.domain.CloudResource;
import com.cma.discovery.domain.CloudResourceRepository;
import com.cma.discovery.domain.CloudSupplement;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskDispatch;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.CredentialType;
import com.cma.discovery.domain.NodeTaskChannel;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 云 API 同步用例（T3-04~T3-07，D-02、ADR-13）。
 * 凭据明文（AK/SK）仅经内存与节点 mTLS 流传递，控制台不落库、不写任何日志。
 */
@Service
public class CloudSyncService {

    private static final Logger log = LoggerFactory.getLogger(CloudSyncService.class);
    private static final Set<String> PROVIDERS = Set.of("aliyun", "huawei", "tencent", "ctyun");
    private static final Map<String, String> RESOURCE_ARRAY_KEYS = Map.of(
            "disks", "disk",
            "vpcs", "vpc",
            "subnets", "subnet",
            "security_groups", "security_group",
            "load_balancers", "load_balancer",
            "eips", "eip",
            "buckets", "bucket");

    private final CloudResourceRepository cloudResources;
    private final CollectTaskRepository tasks;
    private final CredentialRepository credentials;
    private final NodeTaskChannel channel;
    private final ActiveProjectGuard projectGuard;
    private final AuditService audit;
    private final ObjectMapper mapper;
    private final Clock clock;

    public CloudSyncService(CloudResourceRepository cloudResources, CollectTaskRepository tasks,
                            CredentialRepository credentials, NodeTaskChannel channel,
                            ActiveProjectGuard projectGuard, AuditService audit,
                            ObjectMapper mapper, Clock clock) {
        this.cloudResources = cloudResources;
        this.tasks = tasks;
        this.credentials = credentials;
        this.channel = channel;
        this.projectGuard = projectGuard;
        this.audit = audit;
        this.mapper = mapper;
        this.clock = clock;
    }

    public record TriggerCommand(UUID nodeId, String provider, List<String> regions,
                                 String credentialAlias, Integer perfDays) {
    }

    public CollectTask triggerSync(UUID tenantId, UUID projectId, UUID actor, TriggerCommand cmd) {
        projectGuard.requireWritable(projectId);
        if (cmd == null) {
            throw invalid("body", "请求体不能为空");
        }
        if (cmd.nodeId() == null) {
            throw invalid("nodeId", "不能为空");
        }
        String provider = cmd.provider() == null ? "" : cmd.provider().trim().toLowerCase(Locale.ROOT);
        if (!PROVIDERS.contains(provider)) {
            throw invalid("provider", "取值为 aliyun、huawei、tencent 或 ctyun");
        }
        String alias = cmd.credentialAlias() == null ? "" : cmd.credentialAlias().trim();
        if (alias.isEmpty()) {
            throw invalid("credentialAlias", "不能为空");
        }
        validateCloudCredential(tenantId, projectId, cmd.nodeId(), alias);

        if (cmd.regions() == null || cmd.regions().isEmpty()) {
            throw invalid("regions", "至少指定一个地域");
        }
        Set<String> targets = new LinkedHashSet<>();
        for (String region : cmd.regions()) {
            if (region != null && !region.isBlank()) {
                targets.add(provider + ":" + region.trim());
            }
        }
        if (targets.isEmpty()) {
            throw invalid("regions", "至少指定一个有效地域");
        }

        int perfDays = cmd.perfDays() == null ? CollectTaskOptions.DEFAULT_PERF_DAYS : cmd.perfDays();
        if (perfDays != 7 && perfDays != 14 && perfDays != 30) {
            throw invalid("perfDays", "取值为 7、14 或 30");
        }

        Instant now = clock.instant();
        CollectTaskOptions options = new CollectTaskOptions(
                alias, List.of(), List.of("cloud_resources", "metrics"), perfDays, 10);
        CollectTask task = new CollectTask(
                Ids.uuidv7(), tenantId, projectId, cmd.nodeId(),
                "云 API 同步（" + provider + "）", "cloud_api", List.copyOf(targets),
                options, CollectTaskStatus.PENDING, 0, List.of(), actor, null, now, now, null, null);

        tasks.insert(task);
        try {
            channel.dispatch(tenantId, projectId, cmd.nodeId(), new CollectTaskDispatch(
                    task.id().toString(), projectId.toString(), task.method(), task.targets(),
                    alias, List.of(), options.items(), perfDays, options.concurrency(), actor.toString()));
        } catch (RuntimeException e) {
            tasks.delete(tenantId, projectId, task.id());
            throw e;
        }

        audit.record(tenantId, actor, projectId, AuditActions.CLOUD_SYNC, task.id().toString(), Map.of(
                "provider", provider,
                "nodeId", cmd.nodeId().toString(),
                "regions", String.join(",", targets),
                "perfDays", perfDays));
        return task;
    }

    public List<CloudResource> listResources(UUID tenantId, UUID projectId, String provider, String resourceKind) {
        CustomerScope.requireFrozen();
        return cloudResources.findResources(tenantId, projectId, provider, resourceKind);
    }

    public List<CloudSupplement> listSupplements(UUID tenantId, UUID projectId, String provider) {
        CustomerScope.requireFrozen();
        return cloudResources.findSupplements(tenantId, projectId, provider);
    }

    /** 从 source=cloud_api 的 HostRecord payload 中提取非主机云资源与 ADR-13 缺失项入库。 */
    public void ingestFromHostPayload(UUID tenantId, UUID projectId, String payloadJson, Instant collectedAt) {
        if (payloadJson == null || payloadJson.isBlank()) {
            return;
        }
        try {
            JsonNode root = mapper.readTree(payloadJson);
            JsonNode cloudMeta = root.path("cloud");
            String provider = cloudMeta.path("provider").asText("").trim().toLowerCase(Locale.ROOT);
            String region = cloudMeta.path("region").asText("").trim();
            if (provider.isEmpty() || region.isEmpty()) {
                return;
            }
            Instant ts = collectedAt == null ? clock.instant() : collectedAt;

            JsonNode resources = root.path("cloud_resources");
            if (resources.isObject()) {
                var fields = resources.fields();
                while (fields.hasNext()) {
                    Map.Entry<String, JsonNode> entry = fields.next();
                    String kind = RESOURCE_ARRAY_KEYS.get(entry.getKey());
                    if (kind == null || !entry.getValue().isArray()) {
                        continue;
                    }
                    for (JsonNode item : entry.getValue()) {
                        String resId = item.hasNonNull("id") ? item.path("id").asText()
                                : item.path("name").asText("");
                        if (resId.isBlank()) {
                            continue;
                        }
                        String name = item.hasNonNull("name") ? item.path("name").asText() : resId;
                        cloudResources.upsertResource(new CloudResource(
                                Ids.uuidv7(), tenantId, projectId, provider, region, kind,
                                resId, name, item.toString(), ts));
                    }
                }
            }

            JsonNode supplements = root.path("supplements");
            if (supplements.isArray()) {
                for (JsonNode sup : supplements) {
                    String item = sup.path("item").asText("").trim();
                    if (item.isEmpty()) {
                        continue;
                    }
                    String reason = sup.hasNonNull("reason") ? sup.path("reason").asText() : null;
                    String fallback = sup.path("fallback").asText("none").trim();
                    cloudResources.upsertSupplement(new CloudSupplement(
                            Ids.uuidv7(), tenantId, projectId, provider, region, item, reason, fallback, ts));
                }
            }
        } catch (JsonProcessingException e) {
            // 不输出 payload 片段，避免把资源详情写入日志
            log.debug("failed to parse cloud_api payload");
        }
    }

    private void validateCloudCredential(UUID tenantId, UUID projectId, UUID nodeId, String alias) {
        CredentialMetadata metadata = credentials.find(tenantId, projectId, alias)
                .orElseThrow(() -> invalid("credentialAlias", "凭据不存在"));
        if (!metadata.nodeId().equals(nodeId)) {
            throw invalid("credentialAlias", "凭据不在所选节点上");
        }
        if (metadata.type() != CredentialType.CLOUD_AK_SK) {
            throw invalid("credentialAlias", "云 API 同步需使用 cloud_ak_sk 凭据");
        }
    }

    private static BizException invalid(String field, String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message, List.of(new FieldViolation(field, message)));
    }
}
