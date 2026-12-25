package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.CredentialResponse;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeRepository;
import com.cma.nodegateway.domain.NodeSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** T2-01 凭据下发：在线采集节点请求/确认、离线与失败结构化错误、超时 */
@ExtendWith(MockitoExtension.class)
class NodeCredentialServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final String SECRET_MARKER = "S3CR3T-MARKER-credential-value";

    @Mock
    private NodeRepository nodes;

    private NodeSessionRegistry sessions;
    private NodeCredentialService service;

    @BeforeEach
    void setUp() {
        sessions = new NodeSessionRegistry();
        service = new NodeCredentialService(nodes, sessions, Clock.fixed(NOW, ZoneOffset.UTC), 150);
    }

    private NodeRecord node(String mode, UUID projectId, Instant revokedAt) {
        return new NodeRecord(NODE, TENANT, projectId, mode, "采集节点-1", "1.0.0", "serial",
                NOW.plus(Duration.ofDays(365)), NOW, NOW, 0, revokedAt);
    }

    private void onlineNode() {
        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", PROJECT, null)));
        sessions.register(new NodeSession(NODE.toString(), "collect", "1.0.0", "cma.node.v1", NOW),
                () -> { });
    }

    @Test
    void storeSendsRequestAndWaitsForConfirmation() {
        onlineNode();
        AtomicReference<ConsoleMessage> sent = new AtomicReference<>();
        sessions.register(new NodeSession(NODE.toString(), "collect", "1.0.0", "cma.node.v1", NOW), () -> { },
                message -> {
                    sent.set(message);
                    CredentialResponse response = CredentialResponse.newBuilder()
                            .setRequestId(message.getCredentialStoreRequest().getRequestId())
                            .setAlias("prod-ssh")
                            .setAction("store")
                            .setOk(true)
                            .build();
                    service.complete(NODE, response);
                    return true;
                });

        service.storeCredential(TENANT, PROJECT, NODE, "prod-ssh", "ssh_password", "readonly",
                SECRET_MARKER.getBytes(java.nio.charset.StandardCharsets.UTF_8), "", true, "v1");

        assertTrue(sent.get().hasCredentialStoreRequest());
        var request = sent.get().getCredentialStoreRequest();
        assertEquals("prod-ssh", request.getAlias());
        assertEquals("ssh_password", request.getType());
        assertEquals("readonly", request.getUsername());
        assertArrayEquals(SECRET_MARKER.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                request.getSecret().toByteArray());
        assertTrue(request.getAutoDelete());
        assertEquals("v1", request.getCredentialVersion());
        assertFalse(request.getRequestId().isEmpty());
    }

    @Test
    void deleteSendsRequestAndWaitsForConfirmation() {
        onlineNode();
        AtomicReference<ConsoleMessage> sent = new AtomicReference<>();
        sessions.register(new NodeSession(NODE.toString(), "collect", "1.0.0", "cma.node.v1", NOW), () -> { },
                message -> {
                    sent.set(message);
                    service.complete(NODE, CredentialResponse.newBuilder()
                            .setRequestId(message.getCredentialDeleteRequest().getRequestId())
                            .setAlias("prod-ssh")
                            .setAction("delete")
                            .setOk(true)
                            .build());
                    return true;
                });

        service.deleteCredential(TENANT, PROJECT, NODE, "prod-ssh", "v1");
        assertEquals("v1", sent.get().getCredentialDeleteRequest().getExpectedVersion());

        assertTrue(sent.get().hasCredentialDeleteRequest());
        assertEquals("prod-ssh", sent.get().getCredentialDeleteRequest().getAlias());
    }

    @Test
    void offlineNodeReturnsStructuredError() {
        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", PROJECT, null)));
        BizException e = assertThrows(BizException.class,
                () -> service.storeCredential(TENANT, PROJECT, NODE, "a", "ssh_password", "u", "s".getBytes(), "", false, "v1"));
        assertEquals(ErrorCode.NODE_OFFLINE, e.errorCode());
    }

    @Test
    void nodeFailureReturnsSyncFailedWithoutSecret() {
        onlineNode();
        sessions.register(new NodeSession(NODE.toString(), "collect", "1.0.0", "cma.node.v1", NOW), () -> { },
                message -> {
                    service.complete(NODE, CredentialResponse.newBuilder()
                            .setRequestId(message.getCredentialStoreRequest().getRequestId())
                            .setAlias("a")
                            .setAction("store")
                            .setOk(false)
                            .setError("credentials: vault write failed")
                            .build());
                    return true;
                });
        BizException e = assertThrows(BizException.class,
                () -> service.storeCredential(TENANT, PROJECT, NODE, "a", "ssh_password", "u",
                        SECRET_MARKER.getBytes(), "", false, "v1"));
        assertEquals(ErrorCode.CREDENTIAL_SYNC_FAILED, e.errorCode());
        assertFalse(e.getMessage().contains(SECRET_MARKER));
    }

    @Test
    void timeoutReturnsStructuredError() {
        onlineNode();
        sessions.register(new NodeSession(NODE.toString(), "collect", "1.0.0", "cma.node.v1", NOW), () -> { },
                message -> true);
        BizException e = assertThrows(BizException.class,
                () -> service.storeCredential(TENANT, PROJECT, NODE, "a", "ssh_password", "u", "s".getBytes(), "", false, "v1"));
        assertEquals(ErrorCode.CREDENTIAL_SYNC_FAILED, e.errorCode());
    }

    @Test
    void rejectsMissingOtherProjectMigrateAndRevokedNodes() {
        when(nodes.findById(NODE)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.storeCredential(TENANT, PROJECT, NODE, "a", "ssh_password", "u", "s".getBytes(), "", false, "v1"))
                .errorCode());

        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", UUID.randomUUID(), null)));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.storeCredential(TENANT, PROJECT, NODE, "a", "ssh_password", "u", "s".getBytes(), "", false, "v1"))
                .errorCode());

        when(nodes.findById(NODE)).thenReturn(Optional.of(node("migrate", PROJECT, null)));
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.storeCredential(TENANT, PROJECT, NODE, "a", "ssh_password", "u", "s".getBytes(), "", false, "v1"))
                .errorCode());

        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", PROJECT, NOW)));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.storeCredential(TENANT, PROJECT, NODE, "a", "ssh_password", "u", "s".getBytes(), "", false, "v1"))
                .errorCode());
    }

    @Test
    void ignoresResponsesForUnknownRequestOrWrongNode() {
        service.complete(NODE, CredentialResponse.newBuilder().setRequestId("unknown").setOk(true).build());
        service.complete(null, null);
    }
}
