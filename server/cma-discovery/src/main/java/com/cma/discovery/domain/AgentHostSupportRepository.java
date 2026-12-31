package com.cma.discovery.domain;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Agent 安装前的主机系统信息查询与能力回退标记端口（T3-02）。
 */
public interface AgentHostSupportRepository {

    record KnownHost(UUID id, String ip, String hostname, String osName, String osVersion, boolean agentFallback,
                     List<String> publicIps) {

        public KnownHost {
            publicIps = publicIps == null ? List.of() : List.copyOf(publicIps);
        }

        /** 兼容历史构造：无云侧公网地址。 */
        public KnownHost(UUID id, String ip, String hostname, String osName, String osVersion, boolean agentFallback) {
            this(id, ip, hostname, osName, osVersion, agentFallback, List.of());
        }
    }

    /** 控制路由取自同一条 Agent 上报，地址保留节点匹配使用的原文。 */
    record HostAgentState(String status, UUID nodeId, String hostIp) {
    }

    List<KnownHost> findByProject(UUID tenantId, UUID projectId);

    int countFallbackHosts(UUID tenantId, UUID projectId, Collection<String> targets);

    /** 按目标（IP 或主机名，忽略大小写）解析项目内主机标识 */
    Optional<UUID> findHostIdByTarget(UUID tenantId, UUID projectId, String target);

    /** 查询项目内主机当前 Agent 状态；主机不存在时为空 */
    default Optional<HostAgentState> findAgentState(UUID tenantId, UUID projectId, UUID hostId) {
        return Optional.empty();
    }

    /** 收到 Agent 上报（source=agent）：当前状态置为 installed 并记录上报时间 */
    default void recordAgentReport(UUID tenantId, UUID projectId, UUID hostId, UUID nodeId, String hostIp,
                                   Instant collectedAt, Instant at) {
    }

    /** 仅为已安装主机更新控制路由，不将性能指标计作配置快照或安装事件。 */
    default void recordAgentMetric(UUID tenantId, UUID projectId, UUID hostId, UUID nodeId, String hostIp,
                                   Instant metricAt) {
    }

    /** 收到 stop / uninstall 成功回执：更新当前 Agent 状态与最近控制时间 */
    default void recordAgentControl(AgentControlRecord request, String status, Instant at) {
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
