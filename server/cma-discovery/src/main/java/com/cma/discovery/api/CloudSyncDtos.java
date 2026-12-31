package com.cma.discovery.api;

import com.cma.discovery.domain.CloudResource;
import com.cma.discovery.domain.CloudSupplement;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 云 API 同步请求与响应 DTO（T3-04~T3-07）。
 */
public final class CloudSyncDtos {

    private CloudSyncDtos() {}

    public record TriggerRequest(
            @NotNull UUID nodeId,
            @NotBlank String provider,
            @NotEmpty List<String> regions,
            @NotBlank String credentialAlias,
            Integer perfDays, UUID sourceTaskId) {
    }

    public record CloudResourceResponse(
            UUID id, String provider, String region, String resourceKind, String resourceId,
            String name, String payloadJson, Instant syncedAt) {
        public static CloudResourceResponse of(CloudResource r) {
            return new CloudResourceResponse(r.id(), r.provider(), r.region(), r.resourceKind(),
                    r.resourceId(), r.name(), r.payloadJson(), r.syncedAt());
        }
    }

    public record CloudSupplementResponse(
            UUID id, String provider, String region, String item, String reason,
            String fallback, Instant updatedAt) {
        public static CloudSupplementResponse of(CloudSupplement s) {
            return new CloudSupplementResponse(s.id(), s.provider(), s.region(), s.item(),
                    s.reason(), s.fallback(), s.updatedAt());
        }
    }
}
