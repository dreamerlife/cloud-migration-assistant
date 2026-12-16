package com.cma.nodegateway.domain;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 节点记录：必填校验、在线派生、证书续签窗口 */
class NodeRecordTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    private static NodeRecord node(Instant lastSeen, Instant revokedAt) {
        return new NodeRecord(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "collect", "采集节点-1",
                "1.0.0", "abc", NOW.plusSeconds(86400 * 365), NOW, lastSeen, 0, revokedAt);
    }

    @Test
    void requiresIdentifiersModeAndName() {
        UUID id = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class, () -> new NodeRecord(null, tenantId, projectId, "collect",
                "n", null, null, null, null, null, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new NodeRecord(id, tenantId, null, "collect",
                "n", null, null, null, null, null, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new NodeRecord(id, tenantId, projectId, " ",
                "n", null, null, null, null, null, 0, null));
        assertThrows(IllegalArgumentException.class, () -> new NodeRecord(id, tenantId, projectId, "collect",
                " ", null, null, null, null, null, 0, null));
    }

    @Test
    void derivesOnlineFromLastSeen() {
        assertTrue(node(NOW, null).isOnline(NOW));
        assertFalse(node(NOW.minusSeconds(90), null).isOnline(NOW));
        assertFalse(node(NOW, NOW).isOnline(NOW), "已注销节点不算在线");
    }

    @Test
    void copiesWithNewVersionAndCertificate() {
        NodeRecord original = node(NOW, null);

        NodeRecord upgraded = original.withVersion("1.1.0").withCertificate("def", NOW.plusSeconds(86400 * 30));

        assertEquals("1.1.0", upgraded.version());
        assertEquals("def", upgraded.certSerial());
        assertEquals("1.0.0", original.version(), "原记录不变");
        assertTrue(upgraded.shouldRenewCertificate(NOW));
        assertFalse(original.shouldRenewCertificate(NOW));
    }
}
