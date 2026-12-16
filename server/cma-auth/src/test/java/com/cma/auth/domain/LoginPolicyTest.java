package com.cma.auth.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 登录失败锁定策略：连续 5 次失败锁定 15 分钟（架构 8） */
class LoginPolicyTest {

    private final LoginPolicy policy = new LoginPolicy();
    private final Instant now = Instant.parse("2026-12-16T00:00:00Z");

    @Test
    void constantsMatchRequirement() {
        assertEquals(5, LoginPolicy.MAX_FAILED_ATTEMPTS);
        assertEquals(Duration.ofMinutes(15), LoginPolicy.LOCK_DURATION);
    }

    @Test
    void notLockedWithoutLockedUntil() {
        assertFalse(policy.isLocked(null, now));
    }

    @Test
    void lockedUntilFutureIsLocked() {
        assertTrue(policy.isLocked(now.plusSeconds(1), now));
    }

    @Test
    void unlockedWhenLockExpired() {
        assertFalse(policy.isLocked(now.minusSeconds(1), now));
        assertFalse(policy.isLocked(now, now), "锁定时间已到即视为解锁");
    }

    @Test
    void fourthFailureDoesNotLock() {
        LoginPolicy.Attempt attempt = policy.onFailure(3, now);
        assertEquals(4, attempt.failedAttempts());
        assertNull(attempt.lockedUntil());
        assertFalse(attempt.locked());
    }

    @Test
    void fifthFailureLocksAndResetsCounter() {
        LoginPolicy.Attempt attempt = policy.onFailure(4, now);
        assertTrue(attempt.locked());
        assertEquals(0, attempt.failedAttempts(), "锁定后计数清零，解锁后重新累计");
        assertEquals(now.plus(Duration.ofMinutes(15)), attempt.lockedUntil());
    }

    @Test
    void counterAboveLimitStillLocks() {
        LoginPolicy.Attempt attempt = policy.onFailure(9, now);
        assertTrue(attempt.locked());
        assertEquals(0, attempt.failedAttempts());
    }

    @Test
    void successResetsAttempts() {
        LoginPolicy.Attempt attempt = policy.onSuccess();
        assertEquals(0, attempt.failedAttempts());
        assertNull(attempt.lockedUntil());
        assertFalse(attempt.locked());
    }
}
