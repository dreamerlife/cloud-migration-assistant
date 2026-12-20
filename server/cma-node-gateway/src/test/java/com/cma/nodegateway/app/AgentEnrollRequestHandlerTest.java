package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.node.v1.AgentEnrollRequest;
import com.cma.node.v1.AgentEnrollResponse;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.AgentInstallTokenValidator;
import com.cma.nodegateway.domain.NodeCertificateAuthority;
import com.cma.nodegateway.domain.NodeRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentEnrollRequestHandlerTest {

    private static final Instant NOW = Instant.parse("2026-12-20T03:00:00Z");
    private final UUID tenantId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID nodeId = UUID.randomUUID();

    private AgentInstallTokenValidator validator;
    private NodeCertificateAuthority ca;
    private NodeSessionRegistry sessions;
    private AgentEnrollRequestHandler handler;

    @BeforeEach
    void setUp() {
        validator = mock(AgentInstallTokenValidator.class);
        ca = mock(NodeCertificateAuthority.class);
        sessions = mock(NodeSessionRegistry.class);
        handler = new AgentEnrollRequestHandler(validator, ca, sessions, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private NodeRecord node(String mode) {
        return new NodeRecord(nodeId, tenantId, projectId, mode, "节点", "1.0.0", null, null,
                NOW, null, 0, null);
    }

    private NodeMessage request(String requestId, String token, String csr, String hostIp) {
        return NodeMessage.newBuilder().setAgentEnrollRequest(AgentEnrollRequest.newBuilder()
                .setRequestId(requestId).setToken(token).setCsrPem(csr).setHostIp(hostIp)).build();
    }

    private AgentEnrollResponse captureResponse() {
        ArgumentCaptor<ConsoleMessage> cap = ArgumentCaptor.forClass(ConsoleMessage.class);
        verify(sessions, atLeastOnce()).send(eq(nodeId.toString()), cap.capture());
        List<ConsoleMessage> all = cap.getAllValues();
        return all.get(all.size() - 1).getAgentEnrollResponse();
    }

    @Test
    void signsCertificateWithAgentPrefixWhenTokenValid() {
        when(validator.validateAndConsume(tenantId, projectId, nodeId, "tok"))
                .thenReturn(Optional.of(new AgentInstallTokenValidator.Grant(UUID.randomUUID(), projectId)));
        when(ca.sign(eq("csr-pem"), eq("agent:10.0.1.4"), eq(NOW)))
                .thenReturn(new NodeCertificateAuthority.IssuedCertificate("CERT", "01", NOW.plusSeconds(3600)));
        when(ca.caCertificatePem()).thenReturn("CA");

        assertTrue(handler.supports(NodeMessage.BodyCase.AGENT_ENROLL_REQUEST));
        handler.handle(node("collect"), request("r1", "tok", "csr-pem", "10.0.1.4"));

        AgentEnrollResponse resp = captureResponse();
        assertTrue(resp.getOk());
        assertEquals("r1", resp.getRequestId());
        assertEquals("CERT", resp.getCertificatePem());
        assertEquals("CA", resp.getCaCertificatePem());
        assertEquals(NOW.plusSeconds(3600).getEpochSecond(), resp.getExpiresAt());
    }

    @Test
    void rejectsInvalidTokenBadFieldsNonCollectNodeAndCaErrors() {
        // 无效令牌
        when(validator.validateAndConsume(tenantId, projectId, nodeId, "bad")).thenReturn(Optional.empty());
        handler.handle(node("collect"), request("r2", "bad", "csr", "10.0.1.4"));
        AgentEnrollResponse resp = captureResponse();
        assertFalse(resp.getOk());
        assertTrue(resp.getError().contains("无效"));

        // 非法 host_ip / 空 CSR / 空令牌不调用校验
        handler.handle(node("collect"), request("r3", "tok", "csr", "10.0.1.4;rm -rf"));
        resp = captureResponse();
        assertFalse(resp.getOk());
        verify(validator, never()).validateAndConsume(any(), any(), any(), eq("tok"));

        // 非采集节点
        handler.handle(node("migrate"), request("r4", "tok", "csr", "10.0.1.4"));
        resp = captureResponse();
        assertFalse(resp.getOk());
        assertTrue(resp.getError().contains("采集节点"));

        // CA 签发失败（无效 CSR）
        when(validator.validateAndConsume(tenantId, projectId, nodeId, "tok"))
                .thenReturn(Optional.of(new AgentInstallTokenValidator.Grant(UUID.randomUUID(), projectId)));
        when(ca.sign(anyString(), anyString(), any()))
                .thenThrow(new BizException(ErrorCode.BAD_REQUEST, "CSR 无效"));
        handler.handle(node("collect"), request("r5", "tok", "bad-csr", "10.0.1.4"));
        resp = captureResponse();
        assertFalse(resp.getOk());
        assertEquals("CSR 无效", resp.getError());
    }
}
