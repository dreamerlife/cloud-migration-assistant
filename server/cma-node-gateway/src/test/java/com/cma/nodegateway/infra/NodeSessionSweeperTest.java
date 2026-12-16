package com.cma.nodegateway.infra;

import com.cma.common.TenantContext;
import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.NodeDirectory;
import com.cma.nodegateway.domain.NodeOnlinePolicy;
import com.cma.nodegateway.domain.NodeSession;
import com.cma.nodegateway.domain.NodeUploadLedger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 会话清扫：超过 90 秒无上行消息的连接判定离线并关闭；每日清理过期账本 */
@ExtendWith(MockitoExtension.class)
class NodeSessionSweeperTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();

    @Mock
    private NodeDirectory directory;
    @Mock
    private NodeUploadLedger ledger;

    private NodeSessionRegistry sessions;
    private NodeSessionSweeper sweeper;

    @BeforeEach
    void setUp() {
        sessions = new NodeSessionRegistry();
        sweeper = new NodeSessionSweeper(sessions, directory, ledger, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private NodeSessionRegistry.Entry register(String nodeId, Instant lastSeen, AtomicInteger closed) {
        NodeSession session = new NodeSession(nodeId, "collect", "1.0.0", "node-v1", lastSeen);
        return sessions.register(session, closed::incrementAndGet).current();
    }

    @Test
    void closesExpiredSessionAndKeepsActiveOne() {
        AtomicInteger expiredClosed = new AtomicInteger();
        AtomicInteger activeClosed = new AtomicInteger();
        register("expired", NOW.minus(NodeOnlinePolicy.OFFLINE_AFTER).minusSeconds(1), expiredClosed);
        register("active", NOW.minusSeconds(10), activeClosed);

        sweeper.sweep();

        assertEquals(1, expiredClosed.get(), "过期连接应被关闭");
        assertEquals(0, activeClosed.get(), "活跃连接不应被关闭");
        assertEquals(1, sessions.size());
    }

    @Test
    void treatsExactlyTimeoutAsExpired() {
        AtomicInteger closed = new AtomicInteger();
        register("edge", NOW.minus(NodeOnlinePolicy.OFFLINE_AFTER), closed);

        sweeper.sweep();

        assertEquals(1, closed.get(), "恰好达到 90 秒即判定离线");
        assertEquals(0, sessions.size());
    }

    @Test
    void toleratesCloserFailure() {
        NodeSession session = new NodeSession("boom", "collect", "1.0.0", "node-v1", NOW.minusSeconds(600));
        sessions.register(session, () -> {
            throw new IllegalStateException("connection already closed");
        });

        sweeper.sweep();

        assertEquals(0, sessions.size(), "关闭失败不影响清理");
    }

    @Test
    void doesNotCloseWhenSessionAlreadyReplaced() {
        AtomicInteger oldClosed = new AtomicInteger();
        NodeSessionRegistry.Entry stale = register("node-1", NOW.minusSeconds(600), oldClosed);
        // 节点已重连，新会话替换旧会话；旧条目不应再被清扫关闭
        register("node-1", NOW, new AtomicInteger());
        sessions.unregister("node-1", stale);

        sweeper.sweep();

        assertEquals(0, oldClosed.get(), "已被替换的旧连接不应重复关闭");
    }

    @Test
    void purgesLedgerOlderThanFourteenDaysForEachTenantUnderItsContext() {
        UUID otherTenant = UUID.randomUUID();
        when(directory.listTenantIds()).thenReturn(List.of(TENANT, otherTenant));
        AtomicReference<String> firstTenantSeen = new AtomicReference<>();
        AtomicReference<String> secondTenantSeen = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            String tenant = TenantContext.tenantId();
            if (calls.getAndIncrement() == 0) {
                firstTenantSeen.set(tenant);
            } else {
                secondTenantSeen.set(tenant);
            }
            assertNull(TenantContext.userId());
            return 3;
        }).when(ledger).purgeOlderThan(eq(NOW.minus(Duration.ofDays(14))));

        sweeper.purgeLedger();

        verify(ledger, times(2)).purgeOlderThan(NOW.minus(Duration.ofDays(14)));
        assertEquals(TENANT.toString(), firstTenantSeen.get());
        assertEquals(otherTenant.toString(), secondTenantSeen.get());
        assertNull(TenantContext.tenantId(), "清理结束后必须清理上下文");
    }

    @Test
    void purgeKeepsRowsWithinRetention() {
        when(directory.listTenantIds()).thenReturn(List.of(TENANT));
        when(ledger.purgeOlderThan(eq(NOW.minus(Duration.ofDays(14))))).thenReturn(0);

        sweeper.purgeLedger();

        verify(ledger).purgeOlderThan(NOW.minus(Duration.ofDays(14)));
        verify(ledger, never()).purgeOlderThan(NOW);
    }

    @Test
    void continuesPurgingOtherTenantsWhenOneFails() {
        UUID broken = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        when(directory.listTenantIds()).thenReturn(List.of(broken, other));
        doAnswer(invocation -> {
            if (broken.toString().equals(TenantContext.tenantId())) {
                throw new IllegalStateException("tenant connection failed");
            }
            return 2;
        }).when(ledger).purgeOlderThan(eq(NOW.minus(Duration.ofDays(14))));

        sweeper.purgeLedger();

        verify(ledger, times(2)).purgeOlderThan(NOW.minus(Duration.ofDays(14)));
        assertNull(TenantContext.tenantId());
    }
}
