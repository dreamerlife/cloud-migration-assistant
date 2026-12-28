package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.node.v1.CollectTask;
import com.cma.node.v1.ConsoleMessage;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/** T2-07 采集任务下发与取消：在线采集节点发送、节点离线/非采集节点/跨项目结构化错误 */
@ExtendWith(MockitoExtension.class)
class NodeTaskServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();

    @Mock
    private NodeRepository nodes;

    private NodeSessionRegistry sessions;
    private NodeTaskService service;

    @BeforeEach
    void setUp() {
        sessions = new NodeSessionRegistry();
        service = new NodeTaskService(nodes, sessions, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private NodeRecord node(String mode, UUID projectId, Instant revokedAt) {
        return new NodeRecord(NODE, TENANT, projectId, mode, "采集节点-1", "1.0.0", "serial",
                NOW.plus(Duration.ofDays(365)), NOW, NOW, 0, revokedAt);
    }

    private void registerSession() {
        sessions.register(new NodeSession(NODE.toString(), "collect", "1.0.0", "cma.node.v1", NOW), () -> { });
    }

    @Test
    void dispatchSendsCollectTaskToOnlineCollectNode() {
        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", PROJECT, null)));
        registerSession();
        AtomicReference<ConsoleMessage> sent = new AtomicReference<>();
        sessions.register(new NodeSession(NODE.toString(), "collect", "1.0.0", "cma.node.v1", NOW), () -> { },
                message -> {
                    sent.set(message);
                    return true;
                });
        CollectTask task = CollectTask.newBuilder().setTaskId("task-1").setProjectId(PROJECT.toString())
                .setMethod("ssh").addTargets("10.0.0.1").setCredentialAlias("prod-ssh")
                .addJumpHosts(com.cma.node.v1.JumpHost.newBuilder().setAddress("jump:22")
                        .setCredentialAlias("jump-ssh"))
                .addItems("system").setPerfDays(7).setConcurrency(50).setOperator("user-1").build();

        service.dispatch(TENANT, PROJECT, NODE, task);

        assertTrue(sent.get().hasCollectTask());
        CollectTask received = sent.get().getCollectTask();
        assertEquals("task-1", received.getTaskId());
        assertEquals(PROJECT.toString(), received.getProjectId());
        assertEquals("ssh", received.getMethod());
        assertEquals(1, received.getTargetsCount());
        assertEquals("10.0.0.1", received.getTargets(0));
        assertEquals("prod-ssh", received.getCredentialAlias());
        assertEquals("jump:22", received.getJumpHosts(0).getAddress());
        assertEquals("jump-ssh", received.getJumpHosts(0).getCredentialAlias());
        assertEquals(50, received.getConcurrency());
        assertEquals("user-1", received.getOperator());
    }

    @Test
    void samplingRequiresNegotiationOnTheActualSendingSession() {
        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", PROJECT, null)));
        AtomicReference<ConsoleMessage> sent = new AtomicReference<>();
        var task = CollectTask.newBuilder().setTaskId("t").setMethod("ssh")
                .setPerfDays(14).setSamplingEnabled(true).build();
        sessions.register(new NodeSession(NODE.toString(), "collect", "1", "cma.node.v1", NOW, true),
                () -> { }, message -> sent.compareAndSet(null, message));
        service.dispatch(TENANT, PROJECT, NODE, task);
        assertTrue(sent.get().getCollectTask().getSamplingEnabled());
        registerSession();
        BizException conflict = assertThrows(BizException.class, () -> service.dispatch(TENANT, PROJECT, NODE, task));
        assertEquals(ErrorCode.CONFLICT, conflict.errorCode());
    }

    @Test
    void cancelSendsTaskControlCancel() {
        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", PROJECT, null)));
        registerSession();
        AtomicReference<ConsoleMessage> sent = new AtomicReference<>();
        sessions.register(new NodeSession(NODE.toString(), "collect", "1.0.0", "cma.node.v1", NOW), () -> { },
                message -> {
                    sent.set(message);
                    return true;
                });

        service.cancel(TENANT, PROJECT, NODE, "task-1");

        assertTrue(sent.get().hasTaskControl());
        assertEquals("task-1", sent.get().getTaskControl().getTaskId());
        assertEquals("cancel", sent.get().getTaskControl().getAction());
    }

    @Test
    void agentControlBroadcastsToOnlineCollectNodesAndRequiresOnlineNode() {
        when(nodes.findByProject(TENANT, PROJECT))
                .thenReturn(java.util.List.of(node("collect", PROJECT, null)));
        AtomicReference<ConsoleMessage> sent = new AtomicReference<>();
        sessions.register(new NodeSession(NODE.toString(), "collect", "1.0.0", "cma.node.v1", NOW), () -> { },
                message -> {
                    sent.set(message);
                    return true;
                });

        java.util.UUID controlId = java.util.UUID.randomUUID();
        java.time.Instant issuedAt = java.time.Instant.parse("2026-12-20T02:00:00Z");
        java.time.Instant expiresAt = issuedAt.plusSeconds(120);
        service.agentControl(TENANT, PROJECT, "10.0.1.4", "stop", controlId, issuedAt, expiresAt);

        assertTrue(sent.get().hasAgentControlRequest());
        assertEquals("10.0.1.4", sent.get().getAgentControlRequest().getHostIp());
        assertEquals("stop", sent.get().getAgentControlRequest().getAction());
        assertEquals(controlId.toString(), sent.get().getAgentControlRequest().getControlId());
        assertEquals(issuedAt.getEpochSecond(), sent.get().getAgentControlRequest().getIssuedAt());
        assertEquals(expiresAt.getEpochSecond(), sent.get().getAgentControlRequest().getExpiresAt());

        sessions.close(NODE.toString());
        assertEquals(ErrorCode.NODE_OFFLINE, assertThrows(BizException.class,
                () -> service.agentControl(TENANT, PROJECT, "10.0.1.4", "uninstall", controlId, issuedAt, expiresAt))
                .errorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.agentControl(TENANT, PROJECT, "10.0.1.4", "reboot", controlId, issuedAt, expiresAt))
                .errorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.agentControl(TENANT, PROJECT, "10.0.1.4", "stop", controlId, issuedAt, issuedAt))
                .errorCode());
    }

    @Test
    void offlineNodeReturnsStructuredError() {
        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", PROJECT, null)));
        CollectTask task = CollectTask.newBuilder().setTaskId("task-1").build();

        BizException dispatchError = assertThrows(BizException.class,
                () -> service.dispatch(TENANT, PROJECT, NODE, task));
        assertEquals(ErrorCode.NODE_OFFLINE, dispatchError.errorCode());
        BizException cancelError = assertThrows(BizException.class,
                () -> service.cancel(TENANT, PROJECT, NODE, "task-1"));
        assertEquals(ErrorCode.NODE_OFFLINE, cancelError.errorCode());
    }

    @Test
    void rejectsMissingOtherProjectMigrateAndRevokedNodes() {
        CollectTask task = CollectTask.newBuilder().setTaskId("task-1").build();
        when(nodes.findById(NODE)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.dispatch(TENANT, PROJECT, NODE, task)).errorCode());

        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", UUID.randomUUID(), null)));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.dispatch(TENANT, PROJECT, NODE, task)).errorCode());

        when(nodes.findById(NODE)).thenReturn(Optional.of(node("migrate", PROJECT, null)));
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.dispatch(TENANT, PROJECT, NODE, task)).errorCode());

        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", PROJECT, NOW)));
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.dispatch(TENANT, PROJECT, NODE, task)).errorCode());
    }

    @Test
    void sendFailureReturnsNodeOffline() {
        when(nodes.findById(NODE)).thenReturn(Optional.of(node("collect", PROJECT, null)));
        sessions.register(new NodeSession(NODE.toString(), "collect", "1.0.0", "cma.node.v1", NOW), () -> { },
                message -> false);
        CollectTask task = CollectTask.newBuilder().setTaskId("task-1").build();

        assertEquals(ErrorCode.NODE_OFFLINE, assertThrows(BizException.class,
                () -> service.dispatch(TENANT, PROJECT, NODE, task)).errorCode());
    }
}
