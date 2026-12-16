package com.cma.auth.domain;

import com.cma.common.TenantAware;

import java.util.UUID;

/**
 * 访问令牌携带的身份：用户与租户。
 * T1-02 的租户上下文、T1-03 的项目角色在此基础上追加，不改变本记录。
 */
public record CmaPrincipal(UUID userId, UUID tenantId, String email) implements TenantAware {}
