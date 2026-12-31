package com.cma.discovery.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 资源清单主机列表项（T2-11）：合并后的主机字段、来源、角色、标签、逐字段来源与云侧公网地址。 */
public record HostSummary(UUID id, UUID projectId, String ip, String hostname, String osName, String osVersion,
                          Integer vcpu, Integer memGb, UUID appId, String appName, List<String> sources,
                          List<String> flags, List<String> roles, Map<String, String> fieldSources,
                          Instant updatedAt, String agentStatus, Instant agentLastSeenAt, Instant agentControlAt,
                          HostPowerStatus powerStatus, Instant powerStatusAt, List<String> publicIps) {

    /** 兼容历史构造：未提供 Agent 状态时为空，无云侧公网地址。 */
    public HostSummary(UUID id, UUID projectId, String ip, String hostname, String osName, String osVersion,
                       Integer vcpu, Integer memGb, UUID appId, String appName, List<String> sources,
                       List<String> flags, List<String> roles, Map<String, String> fieldSources,
                       Instant updatedAt) {
        this(id, projectId, ip, hostname, osName, osVersion, vcpu, memGb, appId, appName, sources, flags, roles,
                fieldSources, updatedAt, null, null, null, HostPowerStatus.NONE, null, List.of());
    }

    public HostSummary {
        sources = sources == null ? List.of() : List.copyOf(sources);
        flags = flags == null ? List.of() : List.copyOf(flags);
        roles = roles == null ? List.of() : List.copyOf(roles);
        fieldSources = fieldSources == null ? Map.of() : Map.copyOf(fieldSources);
        agentStatus = agentStatus == null || agentStatus.isBlank() ? null : agentStatus;
        publicIps = publicIps == null ? List.of() : List.copyOf(publicIps);
    }
}
