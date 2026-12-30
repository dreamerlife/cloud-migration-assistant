package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.node.v1.Heartbeat;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeCertificateAuthority;
import com.cma.nodegateway.domain.NodeDirectory;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import com.cma.nodegateway.domain.NodeRepository;
import com.cma.nodegateway.domain.NodeUploadLedger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 已注册节点的长连接处理：握手鉴权、按序号幂等、证书续签 */
@ExtendWith(MockitoExtension.class)
class NodeRegistryServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final UUID NODE_ID = UUID.randomUUID();
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();

    @Mock
    private NodeRepository nodes;
    @Mock
    private NodeDirectory directory;
    @Mock
    private NodeUploadLedger ledger;
    @Mock
    private NodeCertificateAuthority certificateAuthority;

    private NodeRegistryService service;

    @BeforeEach
    void setUp() {
        service = new NodeRegistryService(nodes, directory, ledger, certificateAuthority, List.of(),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static NodeRecord node(Instant revokedAt) {
        return new NodeRecord(NODE_ID, TENANT, PROJECT, "collect", "采集节点-1", "1.0.0", "serial",
                NOW.plusSeconds(86400 * 365), NOW, NOW, 0, revokedAt);
    }

    private static NodeMessage heartbeat(long seq) {
        return NodeMessage.newBuilder().setSeq(seq)
                .setHeartbeat(Heartbeat.newBuilder().setTs(NOW.getEpochSecond()).setRunningTasks(1))
                .build();
    }

    @Test
    void resolvesTenantFromDirectoryAfterCheckingCertificate() {
        when(directory.findTenantId(NODE_ID)).thenReturn(Optional.of(TENANT));

        assertEquals(TENANT, service.resolveTenant(NODE_ID.toString(), NODE_ID.toString()));
    }

    @Test
    void rejectsResolvingTenantForCertificateMismatchUnknownOrMalformedNode() {
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BizException.class,
                () -> service.resolveTenant(UUID.randomUUID().toString(), NODE_ID.toString())).errorCode());
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BizException.class,
                () -> service.resolveTenant(null, NODE_ID.toString())).errorCode());

        when(directory.findTenantId(NODE_ID)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.resolveTenant(NODE_ID.toString(), NODE_ID.toString())).errorCode());

        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.resolveTenant("node-1", "node-1")).errorCode());
    }

    @Test
    void authenticatesWhenCertificateMatchesNodeId() {
        when(nodes.findById(NODE_ID)).thenReturn(Optional.of(node(null)));

        NodeRecord authenticated = service.authenticate(NODE_ID.toString(), NODE_ID.toString());

        assertEquals(NODE_ID, authenticated.id());
    }

    @Test
    void rejectsCertificateMismatchUnregisteredRevokedAndMalformedNodeId() {
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BizException.class,
                () -> service.authenticate(UUID.randomUUID().toString(), NODE_ID.toString())).errorCode());
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BizException.class,
                () -> service.authenticate(null, NODE_ID.toString())).errorCode());

        when(nodes.findById(NODE_ID)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.authenticate(NODE_ID.toString(), NODE_ID.toString())).errorCode());

        when(nodes.findById(NODE_ID)).thenReturn(Optional.of(node(NOW)));
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(BizException.class,
                () -> service.authenticate(NODE_ID.toString(), NODE_ID.toString())).errorCode());

        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.authenticate("node-1", "node-1")).errorCode());
    }

    @Test
    void acceptsEachSequenceOnlyOnce() {
        AtomicInteger handled = new AtomicInteger();
        NodeReportHandler handler = new NodeReportHandler() {
            @Override
            public boolean supports(NodeMessage.BodyCase body) {
                return body == NodeMessage.BodyCase.HEARTBEAT;
            }

            @Override
            public void handle(NodeRecord node, NodeMessage message) {
                handled.incrementAndGet();
            }
        };
        service = new NodeRegistryService(nodes, directory, ledger, certificateAuthority, List.of(handler),
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(ledger.record(eq(NODE_ID), eq(TENANT), eq(7L), eq("HEARTBEAT"))).thenReturn(true, false);

        assertTrue(service.accept(node(null), heartbeat(7)));
        assertFalse(service.accept(node(null), heartbeat(7)), "重复序号不再处理");

        assertEquals(1, handled.get(), "处理器只调用一次");
        verify(nodes).advanceSeq(NODE_ID, TENANT, 7L);
    }

    @Test
    void dispatchesMessagesWithoutSequence() {
        NodeMessage message = NodeMessage.newBuilder()
                .setHeartbeat(Heartbeat.newBuilder().setTs(NOW.getEpochSecond()))
                .build();

        assertTrue(service.accept(node(null), message));

        verify(ledger, never()).record(any(), any(), anyLong(), anyString());
        verify(nodes, never()).advanceSeq(any(), any(), anyLong());
    }

    @Test
    void touchesNodeWithCurrentTime() {
        service.touch(node(null), "1.2.0");

        verify(nodes).touch(NODE_ID, TENANT, NOW, "1.2.0");
    }

    @Test
    void renewsCertificateAndUpdatesExpiry() {
        when(certificateAuthority.sign(anyString(), eq(NODE_ID.toString()), eq(NOW)))
                .thenReturn(new NodeCertificateAuthority.IssuedCertificate("CERT", "serial-2",
                        NOW.plusSeconds(86400 * 365)));

        NodeCertificateAuthority.IssuedCertificate issued = service.renew(node(null), "CSR");

        assertEquals("CERT", issued.certificatePem());
        verify(nodes).updateCertificate(NODE_ID, TENANT, "serial-2", NOW.plusSeconds(86400 * 365));
    }

    @Test
    void persistsValidAdvertiseAddrFromHello() {
        service.updateAgentAdvertiseAddr(node(null), " 10.0.0.9:8443 ");

        verify(nodes).updateAgentAdvertiseAddr(NODE_ID, TENANT, "10.0.0.9:8443");
    }

    @Test
    void blankAdvertiseAddrKeepsExistingValueWithoutError() {
        NodeRecord withAddr = new NodeRecord(NODE_ID, TENANT, PROJECT, "collect", "采集节点-1", "1.0.0", "serial",
                NOW.plusSeconds(86400 * 365), NOW, NOW, 0, null, "10.0.0.9:8443");

        service.updateAgentAdvertiseAddr(withAddr, null);
        service.updateAgentAdvertiseAddr(withAddr, "  ");
        service.updateAgentAdvertiseAddr(withAddr, "10.0.0.9:8443");

        verify(nodes, never()).updateAgentAdvertiseAddr(any(), any(), anyString());
    }

    @Test
    void rejectsMalformedAdvertiseAddr() {
        for (String invalid : List.of("node-1", "node-1:", ":8443", "node-1:0", "node-1:65536", "node-1:abc",
                "node-1:8443/extra", "带中文:8443")) {
            assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                    () -> service.updateAgentAdvertiseAddr(node(null), invalid), invalid).errorCode(), invalid);
        }
        verify(nodes, never()).updateAgentAdvertiseAddr(any(), any(), anyString());
    }

    @Test
    void exposesCaCertificate() {
        when(certificateAuthority.caCertificatePem()).thenReturn("CA");

        assertSame("CA", service.caCertificatePem());
    }
}
