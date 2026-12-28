package com.cma.discovery.domain;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 云资源与 ADR-13 缺失项仓储端口（表启用 FORCE RLS）。
 */
public interface CloudResourceRepository {

    void upsertResource(CloudResource resource);

    void upsertSupplement(CloudSupplement supplement);

    List<CloudResource> findResources(UUID tenantId, UUID projectId, String provider, String resourceKind);

    List<CloudSupplement> findSupplements(UUID tenantId, UUID projectId, String provider);

    /** 删除指定厂商/地域/类型下已不在本次同步结果中的陈旧云资源（保留客户导入补齐的资源），返回删除行数 */
    int deleteStaleResources(UUID tenantId, UUID projectId, String provider, String region, String resourceKind,
                             Set<String> keepResourceIds);
}
