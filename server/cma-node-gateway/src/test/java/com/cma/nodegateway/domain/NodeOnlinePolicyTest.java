package com.cma.nodegateway.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 在线判定与证书续签窗口（架构 7.3：心跳 30 秒、90 秒离线、到期前 30 天续签） */
class NodeOnlinePolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    @Test
    void offlineAfterNinetySecondsWithoutTraffic() {
        assertEquals(Duration.ofSeconds(30), NodeOnlinePolicy.HEARTBEAT);
        assertEquals(Duration.ofSeconds(90), NodeOnlinePolicy.OFFLINE_AFTER);

        assertTrue(NodeOnlinePolicy.isOnline(NOW, NOW));
        assertTrue(NodeOnlinePolicy.isOnline(NOW.minusSeconds(89), NOW), "89 秒内仍在线");
        assertFalse(NodeOnlinePolicy.isOnline(NOW.minusSeconds(90), NOW), "满 90 秒判定离线");
        assertFalse(NodeOnlinePolicy.isOnline(NOW.minusSeconds(120), NOW));
        assertFalse(NodeOnlinePolicy.isOnline(null, NOW), "从未上报视为离线");
    }

    @Test
    void renewWithinThirtyDaysBeforeExpiry() {
        assertEquals(Duration.ofDays(30), NodeOnlinePolicy.RENEW_BEFORE);

        assertFalse(NodeOnlinePolicy.shouldRenew(NOW.plus(Duration.ofDays(31)), NOW));
        assertTrue(NodeOnlinePolicy.shouldRenew(NOW.plus(Duration.ofDays(30)), NOW));
        assertTrue(NodeOnlinePolicy.shouldRenew(NOW.plus(Duration.ofDays(1)), NOW));
        assertFalse(NodeOnlinePolicy.shouldRenew(null, NOW));
    }
}
