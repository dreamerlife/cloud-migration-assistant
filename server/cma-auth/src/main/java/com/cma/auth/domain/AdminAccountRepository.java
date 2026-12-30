package com.cma.auth.domain;

import com.cma.common.AdminLevel;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 管理员与账号开通仓储（app_user 不在行级安全与租户插件范围内，所有读写显式带 tenant_id）。
 * 普通登录仍由 {@link UserAccountRepository} 负责。
 */
public interface AdminAccountRepository {

    Optional<AdminAccount> findByEmail(UUID tenantId, String email);

    Optional<AdminAccount> findById(UUID userId, UUID tenantId);

    /** 平台管理员（任意租户，正常只有一个平台保留租户） */
    Optional<AdminAccount> findPlatformAdmin();

    /** 本租户全部账号，按创建时间倒序 */
    List<AdminAccount> listByTenant(UUID tenantId);

    /** 按账号标识批量查询（均在本租户内）；空集合返回空列表 */
    List<AdminAccount> findByIds(UUID tenantId, Collection<UUID> userIds);

    /** 插入账号（passwordHash 可为空）；同租户邮箱冲突时返回 false */
    boolean insert(AdminAccount account, String passwordHash);

    record AdminAccount(UUID id, UUID tenantId, String email, String name, AdminLevel adminLevel,
                        boolean activated, Instant createdAt, boolean customerAccount) {}

    boolean lockCustomerTenant(UUID tenantId);

    boolean hasTenantAdmin(UUID tenantId);

    boolean grantTenantAdmin(UUID tenantId, UUID userId);
}
