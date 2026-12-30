package com.cma.auth.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 租户目录读写（tenant 不在行级安全与租户插件范围内，由平台管理员显式按标识访问）。
 * 仅用于租户创建、平台租户解析与客户租户列表，不查询任何租户业务表。
 */
public interface TenantRepository {

    Optional<Tenant> findPlatformTenant();

    Optional<Tenant> findById(UUID tenantId);

    /** 插入租户；唯一冲突（如平台租户已存在）时返回 false */
    boolean insert(Tenant tenant);

    /** 客户租户列表及其首个租户管理员（历史租户可能尚无管理员，管理字段为空） */
    List<TenantAdminView> listCustomerTenants();

    record TenantAdminView(UUID tenantId, String tenantName, Instant tenantCreatedAt,
                           UUID adminUserId, String adminName, String adminEmail, boolean adminActivated) {}
}
