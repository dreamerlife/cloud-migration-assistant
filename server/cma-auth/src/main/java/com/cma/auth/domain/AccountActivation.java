package com.cma.auth.domain;

import java.time.Instant;
import java.util.UUID;

/** 账号激活令牌（account_activation）：一次性设置密码，未接受、未撤销且未过期时可用 */
public record AccountActivation(UUID id, UUID tenantId, UUID userId, String email,
                                Instant expiresAt, Instant acceptedAt, Instant revokedAt) {

    public boolean isUsable(Instant now) {
        return acceptedAt == null && revokedAt == null && now.isBefore(expiresAt);
    }
}
