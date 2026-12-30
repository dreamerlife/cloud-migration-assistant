package com.cma.auth.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 账号仓储。登录发生在租户上下文建立之前，findByEmail 不按租户过滤；
 * 其余方法一律带租户条件（T1-02 接入租户插件后 app_user 仍由本接口显式过滤）。
 */
public interface UserAccountRepository {

    /** 按邮箱查全部租户下的账号；邮箱在租户内唯一，跨租户可能重名 */
    List<AuthUser> findByEmail(String email);

    /** 按用户与租户查账号 */
    Optional<AuthUser> findById(UUID userId, UUID tenantId);

    /** 记录一次登录失败：更新连续失败次数与锁定时间 */
    void recordFailure(UUID userId, int failedAttempts, Instant lockedUntil);

    /** 登录成功：失败次数清零并解除锁定 */
    void resetFailures(UUID userId);

    /** 仅当密码为空时原子设置首次密码并解除锁定，未更新返回 false */
    boolean setPasswordHash(UUID userId, UUID tenantId, String passwordHash);
}
