package com.cma.nodegateway.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * 节点注册令牌（架构 7.3）：控制台生成，24 小时有效、单次使用，节点用它换取 mTLS 证书。
 * 只保存令牌摘要，明文只在生成时返回一次。
 */
public record NodeRegistrationToken(UUID id, UUID tenantId, UUID projectId, String mode, Instant expiresAt,
                                    Instant usedAt, UUID createdBy, Instant createdAt) {

    /** 令牌有效期 */
    public static final Duration TTL = Duration.ofHours(24);

    public NodeRegistrationToken {
        if (id == null || tenantId == null || projectId == null) {
            throw new IllegalArgumentException("id, tenantId and projectId are required");
        }
        if (mode == null || mode.isBlank()) {
            throw new IllegalArgumentException("mode is required");
        }
        if (expiresAt == null) {
            throw new IllegalArgumentException("expiresAt is required");
        }
    }

    /** 未使用且未过期 */
    public boolean isUsable(Instant now) {
        return usedAt == null && now.isBefore(expiresAt);
    }
}
