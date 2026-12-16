package com.cma.common;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 邀请可用性：未接受且未过期 */
class InvitationTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    private static Invitation invitation(Instant expiresAt, Instant acceptedAt) {
        return new Invitation(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "user@example.com", Role.CUSTOMER, expiresAt, acceptedAt);
    }

    @Test
    void usableWhenNotAcceptedAndNotExpired() {
        assertTrue(invitation(NOW.plusSeconds(60), null).isUsable(NOW));
    }

    @Test
    void unusableWhenExpired() {
        assertFalse(invitation(NOW.minusSeconds(1), null).isUsable(NOW));
    }

    @Test
    void unusableWhenAlreadyAccepted() {
        assertFalse(invitation(NOW.plusSeconds(60), NOW.minusSeconds(1)).isUsable(NOW));
    }
}
