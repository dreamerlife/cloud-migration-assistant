package com.cma.discovery.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * 云 API 同步上报的缺失项与补齐来源（ADR-13）。
 */
public record CloudSupplement(
        UUID id,
        UUID tenantId,
        UUID projectId,
        String provider,
        String region,
        String item,
        String reason,
        String fallback,
        Instant updatedAt) {
}
