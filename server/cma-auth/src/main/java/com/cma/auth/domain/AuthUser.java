package com.cma.auth.domain;

import java.time.Instant;
import java.util.UUID;

/** 账号（app_user）的领域视图；passwordHash 为 null 表示尚未设置密码（受邀客户首次登录前） */
public record AuthUser(
        UUID id,
        UUID tenantId,
        String email,
        String name,
        String passwordHash,
        int failedAttempts,
        Instant lockedUntil) {}
