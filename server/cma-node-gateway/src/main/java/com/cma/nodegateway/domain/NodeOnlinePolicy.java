package com.cma.nodegateway.domain;

import java.time.Duration;
import java.time.Instant;

/**
 * 节点在线判定（架构 7.3、9）：心跳每 30 秒一次，90 秒未收到判定离线。
 * 在线状态由 {@code node.last_seen} 派生，不单独持久化，避免状态与心跳不同步。
 */
public final class NodeOnlinePolicy {

    /** 心跳间隔（秒），握手时通过 Welcome 下发 */
    public static final Duration HEARTBEAT = Duration.ofSeconds(30);

    /** 超过该时长未收到任何上行消息即判定离线 */
    public static final Duration OFFLINE_AFTER = Duration.ofSeconds(90);

    private NodeOnlinePolicy() {}

    public static boolean isOnline(Instant lastSeen, Instant now) {
        return lastSeen != null && now.isBefore(lastSeen.plus(OFFLINE_AFTER));
    }

    /** 证书续签窗口：到期前 30 天内可续签（架构 7.3） */
    public static final Duration RENEW_BEFORE = Duration.ofDays(30);

    public static boolean shouldRenew(Instant expiresAt, Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt.minus(RENEW_BEFORE));
    }
}
