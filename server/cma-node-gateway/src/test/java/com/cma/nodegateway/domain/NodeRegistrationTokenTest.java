package com.cma.nodegateway.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 注册令牌：24 小时有效、单次使用 */
class NodeRegistrationTokenTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    private static NodeRegistrationToken token(Instant expiresAt, Instant usedAt) {
        return new NodeRegistrationToken(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "collect",
                expiresAt, usedAt, UUID.randomUUID(), NOW);
    }

    @Test
    void validForTwentyFourHours() {
        assertEquals(Duration.ofHours(24), NodeRegistrationToken.TTL);
    }

    @Test
    void usableOnlyWhenUnusedAndNotExpired() {
        assertTrue(token(NOW.plusSeconds(3600), null).isUsable(NOW));
        assertFalse(token(NOW, null).isUsable(NOW), "到期即失效");
        assertFalse(token(NOW.plusSeconds(3600), NOW.minusSeconds(1)).isUsable(NOW), "已使用不可复用");
    }

    @Test
    void requiresIdentifiersModeAndExpiry() {
        UUID id = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class, () -> new NodeRegistrationToken(id, tenantId, projectId,
                "collect", null, null, id, NOW));
        assertThrows(IllegalArgumentException.class, () -> new NodeRegistrationToken(id, tenantId, projectId,
                " ", NOW, null, id, NOW));
        assertThrows(IllegalArgumentException.class, () -> new NodeRegistrationToken(null, tenantId, projectId,
                "collect", NOW, null, id, NOW));
    }
}
