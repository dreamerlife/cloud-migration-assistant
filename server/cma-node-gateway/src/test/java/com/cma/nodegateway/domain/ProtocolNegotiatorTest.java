package com.cma.nodegateway.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolNegotiatorTest {

    @Test
    void currentOnlySupportsV1() {
        assertEquals(List.of(ProtocolNegotiator.V1), ProtocolNegotiator.current().supported());
    }

    @Test
    void selectsMutualSupportedProtocol() {
        ProtocolNegotiator negotiator = ProtocolNegotiator.current();
        assertEquals(Optional.of("cma.node.v1"), negotiator.negotiate(List.of("cma.node.v1")));
        assertEquals(Optional.of("cma.node.v1"),
                negotiator.negotiate(List.of("cma.node.v0", "cma.node.v1")));
    }

    @Test
    void returnsEmptyWhenNoCommonProtocol() {
        ProtocolNegotiator negotiator = ProtocolNegotiator.current();
        assertTrue(negotiator.negotiate(List.of("cma.node.v0")).isEmpty());
        assertTrue(negotiator.negotiate(List.of()).isEmpty());
        assertTrue(negotiator.negotiate(null).isEmpty());
    }

    @Test
    void prefersServerOrderWhenCompatibleWithPreviousVersion() {
        ProtocolNegotiator negotiator = new ProtocolNegotiator(List.of("cma.node.v2", "cma.node.v1"));
        assertEquals(Optional.of("cma.node.v2"), negotiator.negotiate(List.of("cma.node.v1", "cma.node.v2")));
        assertEquals(Optional.of("cma.node.v1"), negotiator.negotiate(List.of("cma.node.v1")));
        assertEquals(Optional.of("cma.node.v1"), negotiator.negotiate(List.of("cma.node.v0", "cma.node.v1")));
    }

    @Test
    void rejectsInvalidSupportedList() {
        assertThrows(IllegalArgumentException.class, () -> new ProtocolNegotiator(List.of()));
        assertThrows(NullPointerException.class, () -> new ProtocolNegotiator(null));
        assertThrows(IllegalArgumentException.class, () -> new ProtocolNegotiator(List.of(" ")));
        assertThrows(IllegalArgumentException.class, () -> {
            List<String> protocols = new java.util.ArrayList<>();
            protocols.add(null);
            new ProtocolNegotiator(protocols);
        });
    }
}
