package com.cma.discovery.domain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 主机详情（T2-11）：基础信息与来源/字段来源、识别出的中间件/数据库（T2-09），
 * 以及最新有效快照中的进程、监听端口、磁盘与分区。
 */
public record HostDetail(HostSummary host, List<MiddlewareEntry> middleware, List<ProcessEntry> processes,
                         List<PortEntry> ports, List<DiskEntry> disks, List<PartitionEntry> partitions,
                         SamplingEntry sampling) {

    public HostDetail(HostSummary host, List<MiddlewareEntry> middleware, List<ProcessEntry> processes,
                      List<PortEntry> ports, List<DiskEntry> disks, List<PartitionEntry> partitions) {
        this(host, middleware, processes, ports, disks, partitions, null);
    }

    /** 主机最新无代理采样作业摘要（A-04）；无作业时为 null。 */
    public record SamplingEntry(String status, String method, java.time.Instant lastSampledAt,
                                java.time.Instant expiresAt, int failureCount, String failureReason,
                                String stopReason, java.time.Instant updatedAt) {
    }

    public record MiddlewareEntry(String type, String version, String instanceKey, Map<String, Object> evidence) {

        public MiddlewareEntry {
            evidence = evidence == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(evidence));
        }
    }

    public record ProcessEntry(int pid, String user, String comm, String args) {
    }

    public record PortEntry(String protocol, String address, int port, String process, int pid) {
    }

    public record DiskEntry(String name, String type, String model, long sizeBytes, Boolean rotational,
                            String mountpoint) {
    }

    public record PartitionEntry(String device, String mountpoint, String fstype, long sizeBytes, long usedBytes,
                                 long availableBytes) {
    }

    public HostDetail {
        middleware = middleware == null ? List.of() : List.copyOf(middleware);
        processes = processes == null ? List.of() : List.copyOf(processes);
        ports = ports == null ? List.of() : List.copyOf(ports);
        disks = disks == null ? List.of() : List.copyOf(disks);
        partitions = partitions == null ? List.of() : List.copyOf(partitions);
    }
}
