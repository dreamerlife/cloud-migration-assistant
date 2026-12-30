package com.cma.nodegateway.api;

import com.cma.common.ApiResponse;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.nodegateway.app.NodeManagementService;
import com.cma.nodegateway.app.NodeRegistrationService;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeRegistrationToken;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 节点管理接口：权限码、租户与项目透传、响应字段映射 */
@ExtendWith(MockitoExtension.class)
class NodeControllerTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    @Mock
    private NodeRegistrationService registration;
    @Mock
    private NodeManagementService management;

    private NodeController controller;
    private TenantAware principal;

    @BeforeEach
    void setUp() {
        controller = new NodeController(registration, management, "console.example.com:9090");
        principal = new TenantAware() {
            @Override
            public UUID tenantId() {
                return TENANT;
            }

            @Override
            public UUID userId() {
                return USER;
            }
        };
    }

    @Test
    void createTokenPassesTenantProjectAndCreator() {
        NodeRegistrationToken record = new NodeRegistrationToken(UUID.randomUUID(), TENANT, PROJECT, "collect",
                NOW.plus(NodeRegistrationToken.TTL), null, USER, NOW);
        when(registration.createToken(TENANT, PROJECT, "collect", USER))
                .thenReturn(new NodeRegistrationService.CreatedToken("plain-token", record));

        ApiResponse<NodeDtos.RegistrationTokenResponse> response =
                controller.createToken(principal, PROJECT, new NodeDtos.RegistrationTokenRequest("collect"));

        assertEquals("plain-token", response.data().token(), "明文令牌只在生成时返回一次");
        assertEquals("collect", response.data().mode());
        assertEquals(NOW.plus(NodeRegistrationToken.TTL), response.data().expiresAt());
        verify(registration).createToken(TENANT, PROJECT, "collect", USER);
    }

    @Test
    void listMapsNodesWithDerivedOnlineState() {
        NodeRecord online = new NodeRecord(NODE, TENANT, PROJECT, "collect", "采集节点-1", "1.0.0", "serial-1",
                NOW.plusSeconds(86400), NOW, NOW, 3, null, "10.0.0.9:8443");
        NodeRecord revoked = new NodeRecord(UUID.randomUUID(), TENANT, PROJECT, "migrate", "迁移节点-1", null, null,
                null, NOW, NOW.minusSeconds(600), 0, NOW);
        when(management.list(TENANT, PROJECT)).thenReturn(List.of(
                new NodeManagementService.NodeView(online, true),
                new NodeManagementService.NodeView(revoked, false)));

        ApiResponse<List<NodeDtos.NodeResponse>> response = controller.list(principal, PROJECT);

        assertEquals(2, response.data().size());
        NodeDtos.NodeResponse first = response.data().get(0);
        assertEquals(NODE, first.id());
        assertEquals(PROJECT, first.projectId());
        assertEquals("collect", first.mode());
        assertEquals("采集节点-1", first.name());
        assertEquals("1.0.0", first.version());
        assertTrue(first.online());
        assertEquals(NOW, first.lastSeen());
        assertEquals(3L, first.lastSeq());
        assertFalse(first.revoked());
        assertEquals("10.0.0.9:8443", first.agentAdvertiseAddr());

        NodeDtos.NodeResponse second = response.data().get(1);
        assertFalse(second.online());
        assertTrue(second.revoked(), "已注销节点 revoked 为 true");
        assertNull(second.version());
        assertNull(second.agentAdvertiseAddr(), "未上报 Agent 接入地址的旧节点为空");
    }

    @Test
    void registrationInfoReturnsConfiguredGrpcAddress() {
        ApiResponse<NodeDtos.RegistrationInfoResponse> response = controller.registrationInfo(principal, PROJECT);

        assertEquals("console.example.com:9090", response.data().grpcAddress());
    }

    @Test
    void registrationInfoReturnsNullWhenNotConfigured() {
        NodeController unconfigured = new NodeController(registration, management, "  ");

        assertNull(unconfigured.registrationInfo(principal, PROJECT).data().grpcAddress(),
                "未配置接入地址时返回 null，由前端提示手工填写");
    }

    @Test
    void revokeDelegatesToManagement() {
        ApiResponse<Void> response = controller.revoke(principal, PROJECT, NODE);

        assertNull(response.data());
        verify(management).revoke(TENANT, PROJECT, NODE);
    }

    @Test
    void tokenAndRevokeRequireTaskWhileListRequiresWorkbench() throws Exception {
        assertEquals(Permission.TASK, permissionOf("createToken"));
        assertEquals(Permission.TASK, permissionOf("revoke"));
        assertEquals(Permission.WORKBENCH, permissionOf("list"));
        assertEquals(Permission.WORKBENCH, permissionOf("registrationInfo"));
    }

    private static Permission permissionOf(String method) throws Exception {
        Method target = null;
        for (Method candidate : NodeController.class.getDeclaredMethods()) {
            if (candidate.getName().equals(method)) {
                target = candidate;
                break;
            }
        }
        assertTrue(target != null, "未找到方法 " + method);
        RequirePerm annotation = target.getAnnotation(RequirePerm.class);
        assertTrue(annotation != null, method + " 必须标注 @RequirePerm");
        return annotation.value();
    }
}
