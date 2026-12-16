package com.cma.nodegateway.api;

import com.cma.common.ApiResponse;
import com.cma.nodegateway.app.NodeRegistrationService;
import com.cma.nodegateway.domain.NodeRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 节点注册接口：令牌 + CSR 换证书，响应带节点标识、节点证书与 CA 证书 */
@ExtendWith(MockitoExtension.class)
class NodeRegistrationControllerTest {

    private static final UUID NODE = UUID.randomUUID();
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    @Mock
    private NodeRegistrationService registration;

    private NodeRegistrationController controller;

    @BeforeEach
    void setUp() {
        controller = new NodeRegistrationController(registration);
    }

    @Test
    void registerReturnsCertificateAndCa() {
        NodeRecord node = new NodeRecord(NODE, TENANT, PROJECT, "collect", "采集节点-1", null, "serial-1",
                NOW.plusSeconds(86400 * 365), NOW, null, 0, null);
        when(registration.register("plain-token", "采集节点-1", "CSR-PEM"))
                .thenReturn(new NodeRegistrationService.Registration(node, "CERT-PEM", "CA-PEM"));

        ApiResponse<NodeDtos.NodeRegistrationResponse> response =
                controller.register(new NodeDtos.NodeRegistrationRequest("plain-token", "采集节点-1", "CSR-PEM"));

        assertEquals(NODE, response.data().nodeId());
        assertEquals("collect", response.data().mode());
        assertEquals("CERT-PEM", response.data().certificatePem());
        assertEquals("CA-PEM", response.data().caCertificatePem(), "CA 证书随响应下发，供节点作为信任根");
        assertEquals(NOW.plusSeconds(86400 * 365), response.data().expiresAt());
        verify(registration).register("plain-token", "采集节点-1", "CSR-PEM");
    }
}
