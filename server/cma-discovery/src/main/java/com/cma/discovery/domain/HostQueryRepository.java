package com.cma.discovery.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 资源清单查询端口（T2-11）：主机分页筛选、详情、筛选项；按租户与项目隔离。 */
public interface HostQueryRepository {

    List<HostSummary> findPage(UUID tenantId, UUID projectId, HostFilter filter, long offset, int limit);

    long count(UUID tenantId, UUID projectId, HostFilter filter);

    /** 返回主机基础信息与中间件识别结果（进程与端口由服务层从 host_snapshot 补齐） */
    Optional<HostDetail> findDetail(UUID tenantId, UUID projectId, UUID hostId);

    HostFilterOptions findFilterOptions(UUID tenantId, UUID projectId);
}
