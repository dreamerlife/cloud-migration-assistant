package com.cma.discovery.domain;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 已合并的主机记录状态（T2-08）：合并前读取当前字段值、来源列表与逐字段来源。
 * publicIps 为云侧公网地址（EIP/固定公网 IP），仅云 API 快照刷新，只读。 */
public record Host(UUID id, UUID tenantId, UUID projectId, String ip, String hostname, String osName,
                   String osVersion, Integer vcpu, Integer memGb, List<HostSource> sources,
                   Map<String, String> fieldSources, List<String> publicIps) {

    public Host {
        sources = sources == null ? List.of() : List.copyOf(sources);
        fieldSources = fieldSources == null ? Map.of() : Map.copyOf(fieldSources);
        publicIps = publicIps == null ? List.of() : List.copyOf(publicIps);
    }
}
