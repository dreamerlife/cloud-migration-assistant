package com.cma.discovery.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * 云 API 同步的非主机资源记录（T3-04~T3-07，D-02）。
 */
public record CloudResource(
        UUID id,
        UUID tenantId,
        UUID projectId,
        String provider,
        String region,
        String resourceKind,
        String resourceId,
        String name,
        String payloadJson,
        Instant syncedAt) {
}
