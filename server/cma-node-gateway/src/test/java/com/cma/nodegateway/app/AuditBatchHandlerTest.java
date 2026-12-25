package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.ProjectStatus;
import com.cma.common.ProjectStatusResolver;
import com.cma.node.v1.AuditBatch;
import com.cma.node.v1.AuditEntry;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class AuditBatchHandlerTest {

    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();

    @Mock
    private AuditService auditService;
    @Mock
    private ProjectStatusResolver statusResolver;

    private AuditBatchHandler handler;
    private NodeRecord node;

    @BeforeEach
    void setUp() {
        handler = new AuditBatchHandler(auditService, statusResolver, Clock.fixed(NOW, ZoneOffset.UTC));
        node = new NodeRecord(NODE, TENANT, PROJECT, "collect", "采集节点", "1.0.0", null, null, NOW, null, 0, null);
        Mockito.lenient().when(statusResolver.resolve(PROJECT)).thenReturn(Optional.of(ProjectStatus.ACTIVE));
    }

    @Test
    void supportsAuditBatchOnly() {
        assertTrue(handler.supports(NodeMessage.BodyCase.AUDIT_BATCH));
        assertFalse(handler.supports(NodeMessage.BodyCase.TASK_EVENT));
    }

    @Test
    void recordsCollectCommandWithOperatorAndCommandTime() {
        long ts = NOW.minusSeconds(30).getEpochSecond();
        NodeMessage message = NodeMessage.newBuilder()
                .setAuditBatch(AuditBatch.newBuilder()
                        .addItems(AuditEntry.newBuilder().setHost("10.0.0.5").setCommand("hostname")
                                .setTaskId("task-a").setSamplingId("sampling-a")
                                .setOperator(USER.toString()).setTs(ts).setResult("ok"))
                        .addItems(AuditEntry.newBuilder().setHost("10.0.0.5").setCommand("rm -rf /")
                                .setOperator(USER.toString()).setTs(ts).setResult("denied")))
                .build();

        handler.handle(node, message);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> detail = ArgumentCaptor.forClass(Map.class);
        verify(auditService, org.mockito.Mockito.times(2)).recordAt(eq(TENANT), eq(USER), eq(PROJECT),
                eq(AuditActions.COLLECT_COMMAND), eq("10.0.0.5"), detail.capture(), eq(Instant.ofEpochSecond(ts)));
        List<Map<String, Object>> details = detail.getAllValues();
        assertEquals("task-a", details.getFirst().get("taskId"));
        assertEquals("sampling-a", details.getFirst().get("samplingId"));
        assertFalse(details.getLast().containsKey("samplingId"));
        assertEquals("hostname", details.get(0).get("command"));
        assertEquals("ok", details.get(0).get("result"));
        assertEquals("rm -rf /", details.get(1).get("command"));
        assertEquals("denied", details.get(1).get("result"));
        assertEquals("10.0.0.5", details.get(1).get("host"));
        assertEquals(NODE.toString(), details.get(1).get("nodeId"));
        assertEquals(ts, details.get(1).get("ts"));
    }

    @Test
    void fallsBackToNodeActorAndNowWhenOperatorOrTsMissing() {
        NodeMessage message = NodeMessage.newBuilder()
                .setAuditBatch(AuditBatch.newBuilder()
                        .addItems(AuditEntry.newBuilder().setHost("h").setCommand("uname -a")
                                .setOperator("not-a-uuid").setTs(0).setResult("ok"))
                        .addItems(AuditEntry.newBuilder().setHost("h").setCommand("")
                                .setResult("ok")))
                .build();

        handler.handle(node, message);

        verify(auditService).recordAt(eq(TENANT), eq(NODE), eq(PROJECT), eq(AuditActions.COLLECT_COMMAND),
                eq("h"), any(), eq(NOW));
        verify(auditService, org.mockito.Mockito.times(1)).recordAt(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void ignoresMessagesWithoutAuditBatch() {
        handler.handle(node, NodeMessage.newBuilder().setHeartbeat(com.cma.node.v1.Heartbeat.newBuilder().setTs(1))
                .build());
        verifyNoInteractions(auditService);
    }

    @Test
    void rejectsAuditBatchForArchivedProject() {
        Mockito.when(statusResolver.resolve(PROJECT)).thenReturn(Optional.of(ProjectStatus.ARCHIVED));
        NodeMessage message = NodeMessage.newBuilder()
                .setAuditBatch(AuditBatch.newBuilder().addItems(AuditEntry.newBuilder()
                        .setHost("10.0.0.5").setCommand("hostname").setResult("ok")))
                .build();

        BizException error = assertThrows(BizException.class, () -> handler.handle(node, message));

        assertEquals(ErrorCode.PROJECT_ARCHIVED, error.errorCode());
        verifyNoInteractions(auditService);
    }
}
