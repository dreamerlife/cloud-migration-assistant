package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CustomerScope;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.discovery.domain.AgentStatus;
import com.cma.discovery.domain.CloudResource;
import com.cma.discovery.domain.CloudResourceRepository;
import com.cma.discovery.domain.HostDetail;
import com.cma.discovery.domain.HostDetectionRepository;
import com.cma.discovery.domain.HostFilter;
import com.cma.discovery.domain.HostFilterOptions;
import com.cma.discovery.domain.HostInventory;
import com.cma.discovery.domain.HostPowerStatus;
import com.cma.discovery.domain.HostQueryRepository;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.HostSummary;
import com.cma.discovery.domain.PerfSampling;
import com.cma.discovery.domain.PerfSamplingRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 资源清单查询（T2-11，D-04）：分页筛选、主机详情与筛选项。
 * 客户角色仅可查看已定版结果，未定版返回 40303（{@link CustomerScope#requireFrozen()}）。
 */
@Service
public class HostQueryService {

    private static final long GIB = 1024L * 1024L * 1024L;
    private static final String CLOUD_DISK_KIND = "disk";
    private static final String DEFAULT_CLOUD_DISK_TYPE = "cloud_disk";

    private final HostQueryRepository hosts;
    private final HostDetectionRepository detections;
    private final CloudResourceRepository cloudResources;
    private final ObjectMapper mapper;
    private PerfSamplingRepository sampling;

    public HostQueryService(HostQueryRepository hosts, HostDetectionRepository detections,
                            CloudResourceRepository cloudResources, ObjectMapper mapper) {
        this.hosts = hosts;
        this.detections = detections;
        this.cloudResources = cloudResources;
        this.mapper = mapper;
    }

    public PageResult<HostSummary> list(UUID tenantId, UUID projectId, PageQuery page, String keyword, String source,
                                        UUID appId, String tag, String powerStatus, String agentStatus) {
        CustomerScope.requireFrozen();
        HostFilter filter = filter(keyword, source, appId, tag, powerStatus, agentStatus);
        List<HostSummary> items = hosts.findPage(tenantId, projectId, filter, page.offset(), page.size());
        long total = hosts.count(tenantId, projectId, filter);
        return PageResult.of(items, total, page);
    }

    @Autowired(required = false)
    public void setSamplingRepository(PerfSamplingRepository sampling) {
        this.sampling = sampling;
    }

    /** 项目内主机显示名批量只读查询（供展示投影使用） */
    public Map<UUID, String> hostNames(UUID tenantId, UUID projectId, Collection<UUID> hostIds) {
        if (tenantId == null || projectId == null || hostIds == null || hostIds.isEmpty()) {
            return Map.of();
        }
        return hosts.findNames(tenantId, projectId, hostIds);
    }

    public HostDetail detail(UUID tenantId, UUID projectId, UUID hostId) {
        CustomerScope.requireFrozen();
        HostDetail detail = hosts.findDetail(tenantId, projectId, hostId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "主机不存在"));
        List<String> payloads = detections.findPayloadsByPriority(tenantId, projectId, hostId);
        HostInventory inventory = HostInventory.firstWithData(payloads, mapper);
        List<HostDetail.ProcessEntry> processes = inventory.processes().stream()
                .map(process -> new HostDetail.ProcessEntry(process.pid(), process.user(), process.comm(),
                        process.args()))
                .toList();
        List<HostDetail.PortEntry> ports = inventory.listeningPorts().stream()
                .map(port -> new HostDetail.PortEntry(port.protocol(), port.address(), port.port(),
                        port.process(), port.pid()))
                .toList();
        List<HostDetail.DiskEntry> disks = inventory.disks().stream()
                .map(disk -> new HostDetail.DiskEntry(disk.name(), disk.type(), disk.model(), disk.sizeBytes(),
                        disk.rotational(), disk.mountpoint()))
                .toList();
        if (disks.isEmpty()) {
            disks = findCloudDisks(tenantId, projectId, payloads);
        }
        List<HostDetail.PartitionEntry> partitions = inventory.partitions().stream()
                .map(partition -> new HostDetail.PartitionEntry(partition.device(), partition.mountpoint(),
                        partition.fstype(), partition.sizeBytes(), partition.usedBytes(), partition.availableBytes()))
                .toList();
        return new HostDetail(detail.host(), detail.middleware(), processes, ports, disks, partitions,
                samplingEntry(tenantId, projectId, hostId));
    }

    private HostDetail.SamplingEntry samplingEntry(UUID tenantId, UUID projectId, UUID hostId) {
        if (sampling == null) {
            return null;
        }
        return sampling.findLatestByHost(tenantId, projectId, hostId)
                .map(this::toSamplingEntry)
                .orElse(null);
    }

    private HostDetail.SamplingEntry toSamplingEntry(PerfSampling job) {
        return new HostDetail.SamplingEntry(
                job.lifecycle().status().name().toLowerCase(Locale.ROOT), job.method(), job.lastSampledAt(),
                job.lifecycle().expiresAt(), job.failureCount(), job.failureReason(),
                job.lifecycle().stopReason() == null ? null
                        : job.lifecycle().stopReason().name().toLowerCase(Locale.ROOT),
                job.updatedAt());
    }

    public HostFilterOptions filters(UUID tenantId, UUID projectId) {
        CustomerScope.requireFrozen();
        return hosts.findFilterOptions(tenantId, projectId);
    }

    private static HostFilter filter(String keyword, String source, UUID appId, String tag,
                                     String powerStatus, String agentStatus) {
        String normalizedKeyword = trimToNull(keyword);
        String normalizedTag = trimToNull(tag);
        HostSource parsedSource = null;
        String normalizedSource = trimToNull(source);
        if (normalizedSource != null) {
            parsedSource = HostSource.parse(normalizedSource).orElseThrow(() -> invalid("source", "来源不合法"));
        }
        String power = trimToNull(powerStatus);
        HostPowerStatus parsedPower = power == null ? null : HostPowerStatus.parse(power)
                .orElseThrow(() -> invalid("powerStatus", "运行状态不合法"));
        String agent = trimToNull(agentStatus);
        if (agent != null) {
            agent = agent.toLowerCase(Locale.ROOT);
            if (!HostFilter.NO_AGENT.equals(agent) && !AgentStatus.isKnown(agent)) {
                throw invalid("agentStatus", "Agent 状态不合法");
            }
        }
        return new HostFilter(normalizedKeyword, parsedSource, appId, normalizedTag, parsedPower, agent);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private List<HostDetail.DiskEntry> findCloudDisks(UUID tenantId, UUID projectId, List<String> payloads) {
        Optional<CloudRef> refOpt = extractCloudRef(payloads);
        if (refOpt.isEmpty()) {
            return List.of();
        }
        CloudRef ref = refOpt.get();
        List<CloudResource> resources = cloudResources.findResources(tenantId, projectId, ref.provider(),
                CLOUD_DISK_KIND);
        if (resources == null || resources.isEmpty()) {
            return List.of();
        }
        List<HostDetail.DiskEntry> result = new ArrayList<>();
        for (CloudResource resource : resources) {
            if (ref.region() != null && resource.region() != null && !ref.region().equals(resource.region())) {
                continue;
            }
            JsonNode root = readJsonObject(resource.payloadJson());
            if (root == null) {
                continue;
            }
            String instanceId = text(root, "instance_id");
            if (!ref.instanceId().equals(instanceId)) {
                continue;
            }
            String name = firstNonBlank(text(root, "name"), trimToNull(resource.name()),
                    trimToNull(resource.resourceId()));
            if (name == null) {
                continue;
            }
            String type = firstNonBlank(text(root, "type"), DEFAULT_CLOUD_DISK_TYPE);
            String model = trimToNull(resource.resourceId());
            long sizeBytes = sizeGbToBytes(root.get("size_gb"));
            result.add(new HostDetail.DiskEntry(name, type, model, sizeBytes, null, null));
        }
        return result;
    }

    private Optional<CloudRef> extractCloudRef(List<String> payloads) {
        if (payloads == null) {
            return Optional.empty();
        }
        for (String payload : payloads) {
            JsonNode root = readJsonObject(payload);
            if (root == null) {
                continue;
            }
            JsonNode cloud = root.path("cloud");
            String instanceId = text(cloud, "instance_id");
            if (instanceId == null) {
                continue;
            }
            String provider = text(cloud, "provider");
            String region = text(cloud, "region");
            return Optional.of(new CloudRef(provider, region, instanceId));
        }
        return Optional.empty();
    }

    private JsonNode readJsonObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = mapper.readTree(json);
            return node != null && node.isObject() ? node : null;
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static long sizeGbToBytes(JsonNode node) {
        if (node == null || node.isNull() || !node.isNumber()) {
            return 0L;
        }
        long gb = node.asLong();
        if (gb <= 0L) {
            return 0L;
        }
        return gb > Long.MAX_VALUE / GIB ? Long.MAX_VALUE : gb * GIB;
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()) {
            return null;
        }
        return trimToNull(value.asText());
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private record CloudRef(String provider, String region, String instanceId) {
    }

    private static BizException invalid(String field, String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message, List.of(new FieldViolation(field, message)));
    }
}
