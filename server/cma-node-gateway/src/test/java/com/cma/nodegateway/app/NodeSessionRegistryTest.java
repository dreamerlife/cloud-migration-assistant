package com.cma.nodegateway.app;

import com.cma.nodegateway.domain.NodeSession;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NodeSessionRegistryTest {

    private static NodeSession session(String nodeId) {
        return new NodeSession(nodeId, "collect", "1.0.0", "cma.node.v1", Instant.now());
    }

    @Test
    void registerFindListAndUnregister() {
        NodeSessionRegistry registry = new NodeSessionRegistry();
        AtomicInteger closed = new AtomicInteger();
        NodeSession s1 = session("node-1");
        NodeSessionRegistry.Registration first = registry.register(s1, closed::incrementAndGet);
        assertTrue(first.replaced().isEmpty());
        assertEquals(1, registry.size());
        assertSame(s1, registry.find("node-1").orElseThrow());
        assertEquals(List.of(s1), registry.sessions());
        assertTrue(registry.find("missing").isEmpty());
        assertTrue(registry.unregister("node-1", first.current()));
        assertEquals(0, registry.size());
        assertEquals(0, closed.get());
        assertFalse(registry.unregister("node-1", first.current()));
    }

    @Test
    void reconnectReplacesOldEntryAndOldUnregisterDoesNotRemoveNew() {
        NodeSessionRegistry registry = new NodeSessionRegistry();
        NodeSession oldSession = session("node-1");
        NodeSession newSession = session("node-1");
        NodeSessionRegistry.Entry oldEntry = registry.register(oldSession, () -> {
        }).current();
        NodeSessionRegistry.Registration second = registry.register(newSession, () -> {
        });
        assertSame(oldEntry, second.replaced().orElseThrow());
        assertEquals(1, registry.size());
        assertSame(newSession, registry.find("node-1").orElseThrow());
        assertFalse(registry.unregister("node-1", oldEntry));
        assertEquals(1, registry.size());
        assertTrue(registry.unregister("node-1", second.current()));
        assertEquals(0, registry.size());
    }

    @Test
    void distinctNodesCoexist() {
        NodeSessionRegistry registry = new NodeSessionRegistry();
        registry.register(session("a"), () -> {
        });
        registry.register(session("b"), () -> {
        });
        assertEquals(2, registry.size());
        assertEquals(2, registry.sessions().size());
        assertTrue(registry.find("a").isPresent());
        assertTrue(registry.find("b").isPresent());
    }

    @Test
    void sendsControlMessageToActiveSession() {
        NodeSessionRegistry registry = new NodeSessionRegistry();
        java.util.concurrent.atomic.AtomicReference<com.cma.node.v1.ConsoleMessage> sent =
                new java.util.concurrent.atomic.AtomicReference<>();
        registry.register(session("node-1"), () -> { }, message -> {
            sent.set(message);
            return true;
        });
        com.cma.node.v1.ConsoleMessage message = com.cma.node.v1.ConsoleMessage.newBuilder()
                .setCredentialDeleteRequest(com.cma.node.v1.CredentialDeleteRequest.newBuilder().setAlias("a"))
                .build();

        assertTrue(registry.send("node-1", message));
        assertEquals(message, sent.get());
        assertFalse(registry.send("missing", message));
        assertFalse(registry.send(null, message));
        registry.register(session("node-2"), () -> { }, ignored -> false);
        assertFalse(registry.send("node-2", message), "发送失败返回 false");
    }

    @Test
    void rejectsNullsAndHandlesNullLookups() {
        NodeSessionRegistry registry = new NodeSessionRegistry();
        assertTrue(registry.find(null).isEmpty());
        assertFalse(registry.unregister(null, null));
        assertFalse(registry.unregister("x", null));
        assertFalse(registry.unregister(null, new NodeSessionRegistry.Entry(session("x"), () -> {
        })));
        assertThrows(NullPointerException.class, () -> registry.register(null, () -> {
        }));
        assertThrows(NullPointerException.class, () -> registry.register(session("x"), null));
        assertThrows(NullPointerException.class, () -> new NodeSessionRegistry.Entry(null, () -> {
        }));
        assertThrows(NullPointerException.class, () -> new NodeSessionRegistry.Entry(session("x"), null));
    }
}
