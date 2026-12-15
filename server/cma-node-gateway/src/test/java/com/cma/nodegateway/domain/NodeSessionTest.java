package com.cma.nodegateway.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NodeSessionTest {

    private static final Instant T0 = Instant.parse("2026-12-15T00:00:00Z");

    private static NodeSession newSession() {
        return new NodeSession("node-1", "NODE_MODE_COLLECT", "1.0.0", ProtocolNegotiator.V1, T0);
    }

    @Test
    void exposesHandshakeFields() {
        NodeSession session = newSession();
        assertEquals("node-1", session.getNodeId());
        assertEquals("NODE_MODE_COLLECT", session.getMode());
        assertEquals("1.0.0", session.getVersion());
        assertEquals(ProtocolNegotiator.V1, session.getProtocol());
        assertEquals(T0, session.getConnectedAt());
        assertEquals(T0, session.getLastSeen());
        assertEquals(0, session.getRunningTasks());
        assertEquals(0, session.getLastAckedSeq());
    }

    @Test
    void nullOptionalFieldsBecomeEmpty() {
        NodeSession session = new NodeSession("node-2", null, null, ProtocolNegotiator.V1, T0);
        assertEquals("", session.getMode());
        assertEquals("", session.getVersion());
    }

    @Test
    void rejectsInvalidConstructorArguments() {
        assertThrows(IllegalArgumentException.class,
                () -> new NodeSession("", "collect", "1", ProtocolNegotiator.V1, T0));
        assertThrows(IllegalArgumentException.class,
                () -> new NodeSession(null, "collect", "1", ProtocolNegotiator.V1, T0));
        assertThrows(IllegalArgumentException.class,
                () -> new NodeSession("n", "collect", "1", " ", T0));
        assertThrows(IllegalArgumentException.class,
                () -> new NodeSession("n", "collect", "1", null, T0));
        assertThrows(NullPointerException.class,
                () -> new NodeSession("n", "collect", "1", ProtocolNegotiator.V1, null));
    }

    @Test
    void heartbeatAdvancesLastSeenAndClampsRunningTasks() {
        NodeSession session = newSession();
        Instant t1 = T0.plusSeconds(30);
        session.onHeartbeat(t1, 3);
        assertEquals(t1, session.getLastSeen());
        assertEquals(3, session.getRunningTasks());
        session.onHeartbeat(T0.plusSeconds(10), -1);
        assertEquals(t1, session.getLastSeen());
        assertEquals(0, session.getRunningTasks());
        assertThrows(NullPointerException.class, () -> session.touch(null));
        assertThrows(NullPointerException.class, () -> session.onHeartbeat(null, 0));
    }

    @Test
    void expiryUsesInclusiveTimeoutBoundary() {
        NodeSession session = newSession();
        Duration timeout = Duration.ofSeconds(90);
        assertFalse(session.isExpired(T0.plusSeconds(89), timeout));
        assertTrue(session.isExpired(T0.plusSeconds(90), timeout));
        assertTrue(session.isExpired(T0.plusSeconds(120), timeout));
        session.touch(T0.plusSeconds(30));
        assertFalse(session.isExpired(T0.plusSeconds(119), timeout));
        assertTrue(session.isExpired(T0.plusSeconds(120), timeout));
        assertThrows(NullPointerException.class, () -> session.isExpired(null, timeout));
        assertThrows(NullPointerException.class, () -> session.isExpired(T0, null));
    }

    @Test
    void acknowledgeIsMonotonic() {
        NodeSession session = newSession();
        assertFalse(session.acknowledge(0));
        assertFalse(session.acknowledge(-1));
        assertTrue(session.acknowledge(1));
        assertFalse(session.acknowledge(1));
        assertTrue(session.acknowledge(3));
        assertFalse(session.acknowledge(2));
        assertEquals(3, session.getLastAckedSeq());
    }
}
