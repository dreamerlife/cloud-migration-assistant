package com.cma.discovery.domain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 从 host_snapshot.payload 中提取的主机运行时清单（T2-09）：进程、监听端口、软件包、服务、存储挂载与磁盘/分区。
 * 字段合同见 docs/protocol/node-v1.md（Linux 与 Windows payload 对齐）。
 */
public record HostInventory(List<ProcessInfo> processes, List<PortInfo> listeningPorts,
                            List<PackageInfo> packages, List<ServiceInfo> services,
                            List<MountInfo> mounts, List<DiskInfo> disks, List<PartitionInfo> partitions) {

    public record ProcessInfo(int pid, String user, String comm, String args) {

        public ProcessInfo(int pid, String comm, String args) {
            this(pid, null, comm, args);
        }
    }

    public record PortInfo(String protocol, String address, int port, String process, int pid) {
    }

    public record PackageInfo(String name, String version, String source) {
    }

    public record ServiceInfo(String name, String description) {
    }

    public record MountInfo(String source, String mountpoint, String fstype) {
    }

    public record DiskInfo(String name, String type, String model, long sizeBytes, Boolean rotational,
                           String mountpoint) {
    }

    public record PartitionInfo(String device, String mountpoint, String fstype, long sizeBytes, long usedBytes,
                                long availableBytes) {
    }

    public HostInventory {
        processes = processes == null ? List.of() : List.copyOf(processes);
        listeningPorts = listeningPorts == null ? List.of() : List.copyOf(listeningPorts);
        packages = packages == null ? List.of() : List.copyOf(packages);
        services = services == null ? List.of() : List.copyOf(services);
        mounts = mounts == null ? List.of() : List.copyOf(mounts);
        disks = disks == null ? List.of() : List.copyOf(disks);
        partitions = partitions == null ? List.of() : List.copyOf(partitions);
    }

    public static HostInventory empty() {
        return new HostInventory(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    /** 是否包含可用于识别/角色推断的运行时数据（仅有主机名/规格等字段时为 false） */
    public boolean hasData() {
        return !processes.isEmpty() || !listeningPorts.isEmpty() || !packages.isEmpty() || !services.isEmpty()
                || !mounts.isEmpty() || !disks.isEmpty() || !partitions.isEmpty();
    }

    /** 按给定顺序取首个含运行时数据的快照清单；全部为空时返回空清单（T2-09、T2-11 共用） */
    public static HostInventory firstWithData(List<String> payloads, ObjectMapper mapper) {
        if (payloads == null) {
            return empty();
        }
        for (String payload : payloads) {
            HostInventory candidate = parse(payload, mapper);
            if (candidate.hasData()) {
                return candidate;
            }
        }
        return empty();
    }

    /** 解析单个 payload；非法 JSON 或非对象返回空清单，缺失/类型不符的数组项被忽略并去重 */
    public static HostInventory parse(String payloadJson, ObjectMapper mapper) {
        if (payloadJson == null || payloadJson.isBlank() || mapper == null) {
            return empty();
        }
        JsonNode root;
        try {
            root = mapper.readTree(payloadJson);
        } catch (JsonProcessingException e) {
            return empty();
        }
        if (root == null || !root.isObject()) {
            return empty();
        }
        JsonNode software = root.path("software");
        JsonNode network = root.path("network");
        JsonNode storage = root.path("storage");
        JsonNode resources = root.path("resources");
        return new HostInventory(
                parseProcesses(software.path("processes")),
                parsePorts(network.path("listening_ports")),
                parsePackages(software.path("packages")),
                parseServices(software.path("services")),
                parseMounts(storage.path("mounts")),
                parseDisks(resources.path("disks")),
                parsePartitions(resources.path("partitions")));
    }

    private static List<ProcessInfo> parseProcesses(JsonNode array) {
        List<ProcessInfo> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode node : array) {
            if (node == null || !node.isObject()) {
                continue;
            }
            String user = text(node, "user");
            String comm = text(node, "comm");
            String args = text(node, "args");
            if (comm == null && args == null) {
                continue;
            }
            int pid = integer(node, "pid");
            if (seen.add(pid + "|" + lower(comm) + "|" + args)) {
                result.add(new ProcessInfo(pid, user, comm, args));
            }
        }
        return result;
    }

    private static List<PortInfo> parsePorts(JsonNode array) {
        List<PortInfo> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode node : array) {
            if (node == null || !node.isObject()) {
                continue;
            }
            int port = integer(node, "port");
            if (port <= 0 || port > 65535) {
                continue;
            }
            String protocol = text(node, "protocol");
            String address = text(node, "address");
            String process = text(node, "process");
            int pid = integer(node, "pid");
            if (seen.add(lower(protocol) + "|" + address + "|" + port + "|" + lower(process) + "|" + pid)) {
                result.add(new PortInfo(protocol, address, port, process, pid));
            }
        }
        return result;
    }

    private static List<PackageInfo> parsePackages(JsonNode array) {
        List<PackageInfo> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode node : array) {
            if (node == null || !node.isObject()) {
                continue;
            }
            String name = text(node, "name");
            if (name == null) {
                continue;
            }
            String version = text(node, "version");
            String source = text(node, "source");
            if (seen.add(lower(name) + "|" + version + "|" + lower(source))) {
                result.add(new PackageInfo(name, version, source));
            }
        }
        return result;
    }

    private static List<ServiceInfo> parseServices(JsonNode array) {
        List<ServiceInfo> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode node : array) {
            if (node == null || !node.isObject()) {
                continue;
            }
            String name = text(node, "name");
            if (name == null) {
                continue;
            }
            String description = text(node, "description");
            if (seen.add(lower(name))) {
                result.add(new ServiceInfo(name, description));
            }
        }
        return result;
    }

    private static List<MountInfo> parseMounts(JsonNode array) {
        List<MountInfo> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode node : array) {
            if (node == null || !node.isObject()) {
                continue;
            }
            String source = text(node, "source");
            String mountpoint = text(node, "mountpoint");
            String fstype = text(node, "fstype");
            if (source == null && mountpoint == null && fstype == null) {
                continue;
            }
            if (seen.add(source + "|" + mountpoint + "|" + lower(fstype))) {
                result.add(new MountInfo(source, mountpoint, fstype));
            }
        }
        return result;
    }

    private static List<DiskInfo> parseDisks(JsonNode array) {
        List<DiskInfo> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (!array.isArray()) {
            return result;
        }
        for (JsonNode node : array) {
            if (node == null || !node.isObject()) {
                continue;
            }
            String name = text(node, "name");
            if (name == null) {
                continue;
            }
            String type = text(node, "type");
            String model = text(node, "model");
            long sizeBytes = nonNegativeLong(node, "size_bytes");
            Boolean rotational = bool(node, "rotational");
            String mountpoint = text(node, "mountpoint");
            String key = lower(name) + "|" + lower(type) + "|" + lower(model) + "|" + sizeBytes + "|" + rotational
                    + "|" + mountpoint;
            if (seen.add(key)) {
                result.add(new DiskInfo(name, type, model, sizeBytes, rotational, mountpoint));
            }
        }
        return result;
    }

    private static List<PartitionInfo> parsePartitions(JsonNode array) {
        List<PartitionInfo> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (!array.isArray()) {
            return result;
        }
        for (JsonNode node : array) {
            if (node == null || !node.isObject()) {
                continue;
            }
            String device = text(node, "device");
            String mountpoint = text(node, "mountpoint");
            String fstype = text(node, "fstype");
            if (device == null && mountpoint == null && fstype == null) {
                continue;
            }
            long sizeBytes = nonNegativeLong(node, "size_bytes");
            long usedBytes = nonNegativeLong(node, "used_bytes");
            long availableBytes = nonNegativeLong(node, "available_bytes");
            String key = lower(device) + "|" + mountpoint + "|" + lower(fstype) + "|" + sizeBytes + "|" + usedBytes
                    + "|" + availableBytes;
            if (seen.add(key)) {
                result.add(new PartitionInfo(device, mountpoint, fstype, sizeBytes, usedBytes, availableBytes));
            }
        }
        return result;
    }

    private static long nonNegativeLong(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isNumber()) {
            return 0;
        }
        return Math.max(value.asLong(), 0);
    }

    private static Boolean bool(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isBoolean()) {
            return null;
        }
        return value.asBoolean();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual()) {
            return null;
        }
        String trimmed = value.asText().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static int integer(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isNumber()) {
            return 0;
        }
        return value.asInt();
    }

    private static String lower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
