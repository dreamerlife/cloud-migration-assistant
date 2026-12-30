package com.cma.auth.infra;

import com.cma.auth.domain.AdminAccountRepository;
import com.cma.common.AdminLevel;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 管理员与账号开通仓储的 MyBatis 实现 */
@Repository
public class MyBatisAdminAccountRepository implements AdminAccountRepository {

    private final AdminAccountMapper mapper;

    public MyBatisAdminAccountRepository(AdminAccountMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<AdminAccount> findByEmail(UUID tenantId, String email) {
        return mapper.selectByEmail(tenantId, email).stream().findFirst().map(MyBatisAdminAccountRepository::toDomain);
    }

    @Override
    public Optional<AdminAccount> findById(UUID userId, UUID tenantId) {
        return mapper.selectById(userId, tenantId).stream().findFirst().map(MyBatisAdminAccountRepository::toDomain);
    }

    @Override
    public Optional<AdminAccount> findPlatformAdmin() {
        return mapper.selectPlatformAdmin().stream().findFirst().map(MyBatisAdminAccountRepository::toDomain);
    }

    @Override
    public List<AdminAccount> listByTenant(UUID tenantId) {
        return mapper.selectByTenant(tenantId).stream().map(MyBatisAdminAccountRepository::toDomain).toList();
    }

    @Override
    public List<AdminAccount> findByIds(UUID tenantId, Collection<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        return mapper.selectByIds(tenantId, userIds).stream()
                .map(MyBatisAdminAccountRepository::toDomain).toList();
    }

    @Override
    public boolean insert(AdminAccount account, String passwordHash) {
        return mapper.insertAccount(account.id(), account.tenantId(), account.email(), account.name(),
                passwordHash, account.adminLevel() == null ? null : account.adminLevel().name(),
                account.createdAt()) > 0;
    }

    private static AdminAccount toDomain(AdminAccountRow row) {
        AdminLevel adminLevel = row.getAdminLevel() == null || row.getAdminLevel().isBlank()
                ? null : AdminLevel.valueOf(row.getAdminLevel());
        return new AdminAccount(row.getId(), row.getTenantId(), row.getEmail(), row.getName(), adminLevel,
                row.getPasswordHash() != null, row.getCreatedAt(), row.isCustomerAccount());
    }

    @Override
    public boolean lockCustomerTenant(UUID tenantId) {
        return mapper.lockCustomerTenant(tenantId) != null;
    }

    @Override
    public boolean hasTenantAdmin(UUID tenantId) {
        return mapper.hasTenantAdmin(tenantId);
    }

    @Override
    public boolean grantTenantAdmin(UUID tenantId, UUID userId) {
        return mapper.grantTenantAdmin(tenantId, userId) == 1;
    }
}
