package com.cma.discovery.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Agent 安装前的主机系统信息查询与能力回退标记端口（T3-02）。
 */
public interface AgentHostSupportRepository {

    record KnownHost(UUID id, String ip, String hostname, String osName, String osVersion, boolean agentFallback) {
    }

    List<KnownHost> findByProject(UUID tenantId, UUID projectId);

    int countFallbackHosts(UUID tenantId, UUID projectId, Collection<String> targets);

    /** 按目标（IP 或主机名，忽略大小写）解析项目内主机标识 */
    Optional<UUID> findHostIdByTarget(UUID tenantId, UUID projectId, String target);

    /** 查询项目内主机当前 IP（用于 Agent 远程控制寻址） */
    default Optional<String> findHostIp(UUID tenantId, UUID projectId, UUID hostId) {
        return Optional.empty();
    }

    void recordCapabilities(UUID tenantId, UUID projectId, UUID hostId,
                            String mode, boolean fallback, String fallbackReason);

    /**
     * 记录或清除 Linux 只读权限不足状态（T3-08，D-07）。
     * 仅当 agent_fallback 与 permission_incomplete 均已消除时才从 host.flags 移除「依赖不完整」。
     */
    default void recordPermissionGap(UUID tenantId, UUID projectId, UUID hostId,
                                     boolean incomplete, String reason) {
    }
}
