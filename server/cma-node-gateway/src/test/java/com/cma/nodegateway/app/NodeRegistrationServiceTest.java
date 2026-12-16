package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TokenDigests;
import com.cma.nodegateway.domain.NodeCertificateAuthority;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeRegistrationToken;
import com.cma.nodegateway.domain.NodeRegistrationTokenRepository;
import com.cma.nodegateway.domain.NodeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 节点注册：生成令牌、令牌换证书（单次有效） */
@ExtendWith(MockitoExtension.class)
class NodeRegistrationServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID CREATOR = UUID.randomUUID();

    @Mock
    private NodeRegistrationTokenRepository tokens;
    @Mock
    private NodeRepository nodes;
    @Mock
    private NodeCertificateAuthority certificateAuthority;

    private NodeRegistrationService service;

    @BeforeEach
    void setUp() {
        service = new NodeRegistrationService(tokens, nodes, certificateAuthority,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static NodeRegistrationToken token(Instant expiresAt, Instant usedAt) {
        return new NodeRegistrationToken(UUID.randomUUID(), TENANT, PROJECT, "collect", expiresAt, usedAt, CREATOR,
                NOW);
    }

    @Test
    void createsTokenStoringOnlyDigest() {
        NodeRegistrationService.CreatedToken created = service.createToken(TENANT, PROJECT, "collect", CREATOR);

        assertNotNull(created.token());
        assertEquals(NOW.plus(NodeRegistrationToken.TTL), created.record().expiresAt());
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(tokens).insert(any(NodeRegistrationToken.class), hash.capture());
        assertEquals(TokenDigests.sha256Hex(created.token()), hash.getValue(), "只保存令牌摘要");
    }

    @Test
    void registersNodeAndIssuesCertificate() {
        String plain = "plain-token";
        when(tokens.findByTokenHash(TokenDigests.sha256Hex(plain)))
                .thenReturn(Optional.of(token(NOW.plusSeconds(3600), null)));
        when(tokens.markUsed(anyString(), eq(NOW))).thenReturn(true);
        when(certificateAuthority.sign(anyString(), anyString(), eq(NOW)))
                .thenReturn(new NodeCertificateAuthority.IssuedCertificate("CERT", "serial-1",
                        NOW.plusSeconds(86400 * 365)));
        when(certificateAuthority.caCertificatePem()).thenReturn("CA");

        NodeRegistrationService.Registration registration = service.register(plain, "采集节点-1", "CSR");

        assertEquals("CERT", registration.certificatePem());
        assertEquals("CA", registration.caCertificatePem());
        assertEquals(PROJECT, registration.node().projectId());
        assertEquals(TENANT, registration.node().tenantId());
        assertEquals("collect", registration.node().mode());
        assertEquals("serial-1", registration.node().certSerial());
        ArgumentCaptor<NodeRecord> saved = ArgumentCaptor.forClass(NodeRecord.class);
        verify(nodes).insert(saved.capture());
        assertEquals(registration.node().id(), saved.getValue().id());
        assertEquals(saved.getValue().id().toString(),
                captureCommonName(), "证书 CN 为节点标识");
    }

    private String captureCommonName() {
        ArgumentCaptor<String> cn = ArgumentCaptor.forClass(String.class);
        verify(certificateAuthority).sign(anyString(), cn.capture(), eq(NOW));
        return cn.getValue();
    }

    @Test
    void rejectsUnknownExpiredAndUsedTokens() {
        when(tokens.findByTokenHash(anyString())).thenReturn(Optional.empty());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.register("unknown", "n", "CSR")).errorCode());

        when(tokens.findByTokenHash(anyString())).thenReturn(Optional.of(token(NOW, null)));
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.register("expired", "n", "CSR")).errorCode());

        when(tokens.findByTokenHash(anyString())).thenReturn(Optional.of(token(NOW.plusSeconds(3600), NOW)));
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.register("used", "n", "CSR")).errorCode());

        verify(nodes, never()).insert(any(NodeRecord.class));
        verify(certificateAuthority, never()).sign(anyString(), anyString(), any(Instant.class));
    }

    @Test
    void rejectsTokenConsumedConcurrently() {
        when(tokens.findByTokenHash(anyString())).thenReturn(Optional.of(token(NOW.plusSeconds(3600), null)));
        when(tokens.markUsed(anyString(), eq(NOW))).thenReturn(false);

        BizException e = assertThrows(BizException.class, () -> service.register("plain", "n", "CSR"));

        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
        assertTrue(e.getMessage().contains("注册令牌"));
        verify(nodes, never()).insert(any(NodeRecord.class));
    }

    @Test
    void rejectsBlankToken() {
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.register(null, "n", "CSR")).errorCode());
    }
}
