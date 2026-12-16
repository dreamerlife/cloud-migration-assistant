package com.cma.nodegateway.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 节点目录（任务 #14）：握手发生在租户上下文建立之前，无法查询启用行级安全的 {@code node} 表，
 * 因此用这张不启用行级安全的映射表把 node_id 解析为 tenant_id，再建立上下文做后续鉴权。
 * 表中只有节点与租户标识，不含任何业务数据。
 */
public interface NodeDirectory {

    /** 登记节点与其租户（节点注册时写入） */
    void register(UUID nodeId, UUID tenantId);

    /** 按节点标识解析租户；未登记时返回空 */
    Optional<UUID> findTenantId(UUID nodeId);

    /** 列出有已注册节点的租户（定时清理账本时逐个租户建立上下文） */
    List<UUID> listTenantIds();
}
