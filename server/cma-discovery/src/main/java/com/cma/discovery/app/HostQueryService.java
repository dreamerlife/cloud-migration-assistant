package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.CustomerScope;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.discovery.domain.HostDetail;
import com.cma.discovery.domain.HostDetectionRepository;
import com.cma.discovery.domain.HostFilter;
import com.cma.discovery.domain.HostFilterOptions;
import com.cma.discovery.domain.HostInventory;
import com.cma.discovery.domain.HostQueryRepository;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.HostSummary;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * 资源清单查询（T2-11，D-04）：分页筛选、主机详情与筛选项。
 * 客户角色仅可查看已定版结果，未定版返回 40303（{@link CustomerScope#requireFrozen()}）。
 */
@Service
public class HostQueryService {

    private final HostQueryRepository hosts;
    private final HostDetectionRepository detections;
    private final ObjectMapper mapper;

    public HostQueryService(HostQueryRepository hosts, HostDetectionRepository detections, ObjectMapper mapper) {
        this.hosts = hosts;
        this.detections = detections;
        this.mapper = mapper;
    }

    public PageResult<HostSummary> list(UUID tenantId, UUID projectId, PageQuery page, String keyword, String source,
                                        UUID appId, String tag) {
        CustomerScope.requireFrozen();
        HostFilter filter = filter(keyword, source, appId, tag);
        List<HostSummary> items = hosts.findPage(tenantId, projectId, filter, page.offset(), page.size());
        long total = hosts.count(tenantId, projectId, filter);
        return PageResult.of(items, total, page);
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
        List<HostDetail.PartitionEntry> partitions = inventory.partitions().stream()
                .map(partition -> new HostDetail.PartitionEntry(partition.device(), partition.mountpoint(),
                        partition.fstype(), partition.sizeBytes(), partition.usedBytes(), partition.availableBytes()))
                .toList();
        return new HostDetail(detail.host(), detail.middleware(), processes, ports, disks, partitions);
    }

    public HostFilterOptions filters(UUID tenantId, UUID projectId) {
        CustomerScope.requireFrozen();
        return hosts.findFilterOptions(tenantId, projectId);
    }

    private static HostFilter filter(String keyword, String source, UUID appId, String tag) {
        String normalizedKeyword = trimToNull(keyword);
        String normalizedTag = trimToNull(tag);
        HostSource parsedSource = null;
        String normalizedSource = trimToNull(source);
        if (normalizedSource != null) {
            parsedSource = HostSource.parse(normalizedSource).orElseThrow(() -> invalid("source", "来源不合法"));
        }
        return new HostFilter(normalizedKeyword, parsedSource, appId, normalizedTag);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static BizException invalid(String field, String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message, List.of(new FieldViolation(field, message)));
    }
}
