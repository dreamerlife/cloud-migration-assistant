package com.cma.common;

import java.time.Instant;
import java.util.UUID;

/**
 * 成员邀请（PJ-03）：客户方成员通过邮箱邀请，首次登录时设置密码。
 *
 * @param acceptedAt 接受时间；为空表示尚未接受
 */
public record Invitation(UUID id, UUID tenantId, UUID projectId, UUID userId, String email, Role role,
                         Instant expiresAt, Instant acceptedAt) {

    /** 未接受且未过期 */
    public boolean isUsable(Instant now) {
        return acceptedAt == null && now.isBefore(expiresAt);
    }
}
