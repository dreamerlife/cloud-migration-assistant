package com.cma.discovery.domain;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** 资源清单查询端口（T2-11）：主机分页筛选、详情、筛选项；按租户与项目隔离。 */
public interface HostQueryRepository {

    List<HostSummary> findPage(UUID tenantId, UUID projectId, HostFilter filter, long offset, int limit);

    long count(UUID tenantId, UUID projectId, HostFilter filter);

    /** 返回主机基础信息与中间件识别结果（进程与端口由服务层从 host_snapshot 补齐） */
    Optional<HostDetail> findDetail(UUID tenantId, UUID projectId, UUID hostId);

    HostFilterOptions findFilterOptions(UUID tenantId, UUID projectId);

    /** 按主机标识批量查询主机显示名（主机名，缺失时取 IP）；空集合返回空映射 */
    Map<UUID, String> findNames(UUID tenantId, UUID projectId, Collection<UUID> hostIds);
}
