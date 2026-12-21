package com.cma.discovery.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Agent 安装令牌元数据（T3-02，D-03）。数据库中只存 SHA-256 摘要，不存明文。
 */
public record AgentInstallToken(
        UUID id,
        UUID tenantId,
        UUID projectId,
        UUID nodeId,
        int maxUses,
        int usedCount,
        Instant expiresAt,
        UUID createdBy,
        Instant createdAt) {

    public boolean expired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    public boolean exhausted() {
        return usedCount >= maxUses;
    }
}
