package com.cma.auth.domain;

import java.time.Duration;
import java.time.Instant;

/**
 * 登录失败锁定策略（架构 8、PRD 第 4 章）：连续 5 次失败锁定 15 分钟。
 * 纯领域规则，不依赖框架与数据库；失败次数与锁定时间由仓储持久化到 app_user。
 */
public final class LoginPolicy {

    /** 连续失败达到该次数即锁定 */
    public static final int MAX_FAILED_ATTEMPTS = 5;
    /** 锁定时长 */
    public static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    /** 锁定时间未到即为锁定中；到期自动解锁，无需人工干预 */
    public boolean isLocked(Instant lockedUntil, Instant now) {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }

    /**
     * 记录一次密码错误。达到上限时锁定并把计数清零，解锁后重新累计。
     *
     * @param failedAttempts 当前已连续失败次数
     * @param now            当前时间
     * @return 新的失败次数、锁定时间与是否触发锁定
     */
    public Attempt onFailure(int failedAttempts, Instant now) {
        int next = failedAttempts + 1;
        if (next >= MAX_FAILED_ATTEMPTS) {
            return new Attempt(0, now.plus(LOCK_DURATION), true);
        }
        return new Attempt(next, null, false);
    }

    /** 登录成功后的状态：计数清零、解除锁定 */
    public Attempt onSuccess() {
        return new Attempt(0, null, false);
    }

    /** 一次失败之后的状态 */
    public record Attempt(int failedAttempts, Instant lockedUntil, boolean locked) {}
}
