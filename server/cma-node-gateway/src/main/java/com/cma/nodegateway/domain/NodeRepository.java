package com.cma.nodegateway.domain;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 节点仓储端口。node 表启用行级安全但应用账号即属主，因此实现必须显式带租户条件。
 */
public interface NodeRepository {

    void insert(NodeRecord node);

    /** 按节点标识查询（握手时用，跨租户唯一） */
    Optional<NodeRecord> findById(UUID nodeId);

    List<NodeRecord> findByProject(UUID tenantId, UUID projectId);

    /** 租户内按标识批量查询节点；空集合返回空列表 */
    List<NodeRecord> findByIds(UUID tenantId, Collection<UUID> nodeIds);

    /** 心跳或任意上行消息：刷新最后活跃时间与版本 */
    void touch(UUID nodeId, UUID tenantId, Instant lastSeen, String version);

    /** 记录已处理的最大上报序号，只向前推进 */
    void advanceSeq(UUID nodeId, UUID tenantId, long seq);

    void updateCertificate(UUID nodeId, UUID tenantId, String serial, Instant expiresAt);

    /** 记录节点在 Hello 中上报的 Agent 接入地址（host:port） */
    void updateAgentAdvertiseAddr(UUID nodeId, UUID tenantId, String address);

    /** 注销节点；已注销时静默忽略 */
    void revoke(UUID nodeId, UUID tenantId, Instant at);
}
