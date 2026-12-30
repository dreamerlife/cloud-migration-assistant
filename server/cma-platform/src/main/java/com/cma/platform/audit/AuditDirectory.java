package com.cma.platform.audit;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * 审计日志展示名称的只读解析端口。实现由应用装配层接入各模块的批量只读能力，
 * 返回 key 为标识、value 为可展示名称的映射；查不到的不出现在映射中。
 */
public interface AuditDirectory {

    /** 租户内账号显示名（姓名，缺失时取邮箱） */
    Map<UUID, String> userNames(UUID tenantId, Collection<UUID> userIds);

    /** 租户内节点名称 */
    Map<UUID, String> nodeNames(UUID tenantId, Collection<UUID> nodeIds);

    /** 项目内采集任务名称 */
    Map<UUID, String> taskNames(UUID tenantId, UUID projectId, Collection<UUID> taskIds);

    /** 项目内主机显示名（主机名，缺失时取 IP） */
    Map<UUID, String> hostNames(UUID tenantId, UUID projectId, Collection<UUID> hostIds);
}