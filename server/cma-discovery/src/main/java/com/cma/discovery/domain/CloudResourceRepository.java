package com.cma.discovery.domain;

import java.util.List;
import java.util.UUID;

/**
 * 云资源与 ADR-13 缺失项仓储端口（表启用 FORCE RLS）。
 */
public interface CloudResourceRepository {

    void upsertResource(CloudResource resource);

    void upsertSupplement(CloudSupplement supplement);

    List<CloudResource> findResources(UUID tenantId, UUID projectId, String provider, String resourceKind);

    List<CloudSupplement> findSupplements(UUID tenantId, UUID projectId, String provider);
}
