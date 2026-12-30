package com.cma.auth.infra;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.cma.auth.domain.AuthUser;
import com.cma.auth.domain.UserAccountRepository;
import com.cma.common.AdminLevel;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 账号仓储的 MyBatis-Plus 实现。
 * app_user 不在行级安全名单内（V1），登录发生在租户上下文之前，
 * 因此本实现显式带租户条件，不依赖 T1-02 的租户插件。
 */
@Repository
public class MyBatisUserAccountRepository implements UserAccountRepository {

    private final AppUserMapper mapper;

    public MyBatisUserAccountRepository(AppUserMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<AuthUser> findByEmail(String email) {
        List<AppUserEntity> rows = mapper.selectList(new QueryWrapper<AppUserEntity>().eq("email", email));
        return rows.stream().map(MyBatisUserAccountRepository::toDomain).toList();
    }

    @Override
    public Optional<AuthUser> findById(UUID userId, UUID tenantId) {
        List<AppUserEntity> rows = mapper.selectList(new QueryWrapper<AppUserEntity>()
                .eq("id", userId)
                .eq("tenant_id", tenantId));
        return rows.stream().findFirst().map(MyBatisUserAccountRepository::toDomain);
    }

    @Override
    public void recordFailure(UUID userId, int failedAttempts, Instant lockedUntil) {
        mapper.update(null, new UpdateWrapper<AppUserEntity>()
                .eq("id", userId)
                .set("failed_attempts", failedAttempts)
                .set("locked_until", lockedUntil));
    }

    @Override
    public void resetFailures(UUID userId) {
        mapper.update(null, new UpdateWrapper<AppUserEntity>()
                .eq("id", userId)
                .set("failed_attempts", 0)
                .set("locked_until", null));
    }

    @Override
    public boolean setPasswordHash(UUID userId, UUID tenantId, String passwordHash) {
        return mapper.update(null, new UpdateWrapper<AppUserEntity>()
                .eq("id", userId)
                .eq("tenant_id", tenantId)
                .isNull("password_hash")
                .set("password_hash", passwordHash)
                .set("failed_attempts", 0)
                .set("locked_until", null)) == 1;
    }

    private static AuthUser toDomain(AppUserEntity entity) {
        AdminLevel adminLevel = entity.getAdminLevel() == null || entity.getAdminLevel().isBlank()
                ? null : AdminLevel.valueOf(entity.getAdminLevel());
        return new AuthUser(entity.getId(), entity.getTenantId(), entity.getEmail(), entity.getName(),
                entity.getPasswordHash(), entity.getFailedAttempts(), entity.getLockedUntil(), adminLevel, entity.isCustomerAccount());
    }
}
