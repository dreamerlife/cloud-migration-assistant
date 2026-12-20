package com.cma.discovery.domain;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Agent 安装前的主机系统信息查询与能力回退标记端口（T3-02）。
 */
public interface AgentHostSupportRepository {

    record KnownHost(UUID id, String ip, String hostname, String osName, String osVersion, boolean agentFallback) {
    }

    List<KnownHost> findByProject(UUID tenantId, UUID projectId);

    int countFallbackHosts(UUID tenantId, UUID projectId, Collection<String> targets);

    void recordCapabilities(UUID tenantId, UUID projectId, UUID hostId,
                            String mode, boolean fallback, String fallbackReason);
}
