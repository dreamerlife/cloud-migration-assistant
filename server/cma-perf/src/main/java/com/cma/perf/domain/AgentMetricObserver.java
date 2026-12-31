package com.cma.perf.domain;

import java.time.Instant;
import java.util.UUID;

/** Agent 有效性能指标观察端口（A-04）：用于更新 Agent 控制路由并触发同主机的无代理采样接管。 */
public interface AgentMetricObserver {

    /** 收到归属到指定主机的 Agent 性能指标点（source=agent）时回调。 */
    void onAgentMetrics(UUID tenantId, UUID projectId, UUID hostId, UUID nodeId, String hostIp, Instant ts);
}
