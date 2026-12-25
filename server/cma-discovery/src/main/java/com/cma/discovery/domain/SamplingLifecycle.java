package com.cma.discovery.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;

import java.time.Duration;
import java.time.Instant;

/** 单主机采样合同。授权按控制台签发时刻计算，节点重连、重启和重复指令不产生新授权。 */
public record SamplingLifecycle(Status status, long revision, Instant startedAt, Instant expiresAt,
                                Instant issuedAt, Instant authorizedUntil, StopReason stopReason) {

    public static final Duration OFFLINE_LIMIT = Duration.ofMinutes(90);
    private static final Duration RENEW_INTERVAL = Duration.ofMinutes(30);

    public enum Status {
        PENDING, RUNNING, DEGRADED, STOPPING, COMPLETED, STOPPED, FAILED
    }

    public enum StopReason {
        MANUAL, PROJECT_ARCHIVED, AGENT_TAKEOVER
    }

    public SamplingLifecycle {
        if (status == null || revision < 1 || startedAt == null || expiresAt == null || authorizedUntil == null
                || issuedAt == null || issuedAt.isBefore(startedAt) || !issuedAt.isBefore(expiresAt)
                || !authorizedUntil.equals(limit(issuedAt, expiresAt))
                || (stopReason != null) != (status == Status.STOPPING || status == Status.STOPPED)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "采样作业状态或授权窗口无效");
        }
    }

    private static Instant limit(Instant issuedAt, Instant expiresAt) {
        Instant limit = issuedAt.plus(OFFLINE_LIMIT);
        return limit.isBefore(expiresAt) ? limit : expiresAt;
    }

    public static SamplingLifecycle start(Instant now, int days) {
        CollectTaskOptions.requirePeriod(days);
        return new SamplingLifecycle(Status.PENDING, 1, now, now.plus(Duration.ofDays(days)),
                now, now.plus(OFFLINE_LIMIT), null);
    }

    private boolean active() {
        return status == Status.PENDING || status == Status.RUNNING || status == Status.DEGRADED;
    }

    public boolean canSample(Instant now) {
        return active() && !now.isBefore(issuedAt) && now.isBefore(authorizedUntil);
    }

    public SamplingLifecycle at(Instant now) {
        if (!active() || now.isBefore(authorizedUntil)) {
            return this;
        }
        return withStatus(now.isBefore(expiresAt) ? Status.DEGRADED : Status.COMPLETED);
    }

    /** 仅用于控制台复核项目、节点、主机和凭据后签发新版本。 */
    public SamplingLifecycle renew(Instant now) {
        if (!active() || now.isBefore(issuedAt.plus(RENEW_INTERVAL)) || !now.isBefore(expiresAt)) {
            return at(now);
        }
        Instant until = limit(now, expiresAt);
        if (!until.isAfter(authorizedUntil)) {
            return this;
        }
        return new SamplingLifecycle(at(now).status(), revision + 1, startedAt, expiresAt, now, until, null);
    }

    public SamplingLifecycle stop(StopReason reason) {
        return active() ? new SamplingLifecycle(Status.STOPPING, revision + 1, startedAt, expiresAt,
                issuedAt, authorizedUntil, reason) : this;
    }

    public SamplingLifecycle report(long version, Status observed, Instant now) {
        if (version > revision) {
            throw new BizException(ErrorCode.CONFLICT, "采样指令版本超前");
        }
        if (version < revision || (!active() && status != Status.STOPPING)) {
            return this;
        }
        if (status == Status.STOPPING) {
            return observed == Status.STOPPED ? withStatus(Status.STOPPED) : this;
        }
        if (!now.isBefore(expiresAt)) {
            return at(now);
        }
        if (observed == Status.FAILED || observed == Status.DEGRADED) {
            return withStatus(observed);
        }
        if (observed == Status.RUNNING && !now.isBefore(issuedAt)) {
            return canSample(now) ? withStatus(observed) : at(now);
        }
        throw new BizException(ErrorCode.CONFLICT, "采样状态转换无效");
    }

    private SamplingLifecycle withStatus(Status next) {
        return status == next ? this : new SamplingLifecycle(next, revision, startedAt, expiresAt,
                issuedAt, authorizedUntil, stopReason);
    }
}
