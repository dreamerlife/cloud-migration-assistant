package com.cma.auth.infra;

import com.cma.auth.domain.Tenant;
import com.cma.auth.domain.TenantRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 租户目录仓储的 MyBatis 实现 */
@Repository
public class MyBatisTenantRepository implements TenantRepository {

    private final TenantMapper mapper;

    public MyBatisTenantRepository(TenantMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<Tenant> findPlatformTenant() {
        return mapper.selectPlatformTenant().stream().findFirst().map(MyBatisTenantRepository::toDomain);
    }

    @Override
    public Optional<Tenant> findById(UUID tenantId) {
        return mapper.selectById(tenantId).stream().findFirst().map(MyBatisTenantRepository::toDomain);
    }

    @Override
    public boolean insert(Tenant tenant) {
        return mapper.insertTenant(tenant.id(), tenant.name(), tenant.kind(), tenant.createdAt()) > 0;
    }

    @Override
    public List<TenantAdminView> listCustomerTenants() {
        return mapper.selectCustomerTenants().stream()
                .map(row -> new TenantAdminView(row.getTenantId(), row.getTenantName(), row.getTenantCreatedAt(),
                        row.getAdminUserId(), row.getAdminName(), row.getAdminEmail(),
                        Boolean.TRUE.equals(row.getAdminActivated())))
                .toList();
    }

    private static Tenant toDomain(TenantRow row) {
        return new Tenant(row.getId(), row.getName(), row.getKind(), row.getCreatedAt());
    }
}
