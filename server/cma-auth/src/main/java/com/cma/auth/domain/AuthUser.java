package com.cma.auth.domain;

import com.cma.common.AdminLevel;

import java.time.Instant;
import java.util.UUID;

/**
 * 账号（app_user）的领域视图；passwordHash 为 null 表示尚未设置密码（受邀客户或管理员开通的待激活账号）。
 * adminLevel 为账号级管理身份，普通账号为 null。
 */
public record AuthUser(
        UUID id,
        UUID tenantId,
        String email,
        String name,
        String passwordHash,
        int failedAttempts,
        Instant lockedUntil,
        AdminLevel adminLevel,
        boolean customerAccount) {}
