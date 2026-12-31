package com.cma.discovery.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Agent 远程控制指令仓储端口（B-04）。表启用 FORCE RLS，所有操作在租户上下文内显式过滤 tenant_id / project_id。
 */
public interface AgentControlRepository {

    void insert(AgentControlRecord record);

    Optional<AgentControlRecord> find(UUID tenantId, UUID projectId, UUID controlId);

    /**
     * 记录 Agent 回传的执行结果：仅更新仍处于 issued 且租户、项目、采集节点、上报地址匹配的指令（重复回执幂等）。
     *
     * @return 更新行数（0 表示指令不存在、已确认或主机不匹配）
     */
    int complete(UUID tenantId, UUID projectId, UUID controlId, UUID nodeId, String hostIp, boolean ok,
                 String error, Instant completedAt);
}