package com.cma.nodegateway.app;

import com.cma.node.v1.ConnectionBatch;
import com.cma.node.v1.HostBatch;
import com.cma.node.v1.HostFailure;
import com.cma.node.v1.HostRecord;
import com.cma.node.v1.NodeMessage;
import com.cma.node.v1.TaskEvent;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeTaskReportSink;
import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** T2-07 节点上报处理器：TaskEvent / HostBatch / ConnectionBatch 协议解析并分发到落库端口 */
@ExtendWith(MockitoExtension.class)
class TaskReportHandlersTest {

    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final NodeRecord NODE_RECORD = new NodeRecord(NODE, TENANT, PROJECT, "collect", "采集节点",
            "1.0.0", null, null, NOW, null, 0, null);

    @Mock
    private NodeTaskReportSink sink;

    @Test
    void taskEventHandlerMapsTaskEventAndFailures() {
        TaskEventHandler handler = new TaskEventHandler(sink);
        assertTrue(handler.supports(NodeMessage.BodyCase.TASK_EVENT));
        assertFalse(handler.supports(NodeMessage.BodyCase.HOST_BATCH));
        NodeMessage message = NodeMessage.newBuilder()
                .setTaskEvent(TaskEvent.newBuilder().setTaskId("task-1").setStatus("failed").setPercent(100)
                        .addFailures(HostFailure.newBuilder().setTarget("10.0.0.2")
                                .setReason("credential_invalid").setDetail("auth failed")))
                .build();

        handler.handle(NODE_RECORD, message);

        ArgumentCaptor<NodeTaskReportSink.TaskEventReport> captor =
                ArgumentCaptor.forClass(NodeTaskReportSink.TaskEventReport.class);
        verify(sink).taskEvent(eq(NODE_RECORD), captor.capture());
        NodeTaskReportSink.TaskEventReport report = captor.getValue();
        assertEquals("task-1", report.taskId());
        assertEquals("failed", report.status());
        assertEquals(100, report.percent());
        assertEquals(1, report.failures().size());
        assertEquals("10.0.0.2", report.failures().get(0).target());
        assertEquals("credential_invalid", report.failures().get(0).reason());
        assertEquals("auth failed", report.failures().get(0).detail());
    }

    @Test
    void hostBatchHandlerMapsPayloadAndCollectedAt() {
        HostBatchHandler handler = new HostBatchHandler(sink);
        assertTrue(handler.supports(NodeMessage.BodyCase.HOST_BATCH));
        long ts = NOW.getEpochSecond();
        NodeMessage message = NodeMessage.newBuilder()
                .setHostBatch(HostBatch.newBuilder().setTaskId("task-1")
                        .addHosts(HostRecord.newBuilder().setIp("10.0.0.5").setHostname("db-01").setSource("ssh")
                                .setPayloadJson(ByteString.copyFromUtf8("{\"schema_version\":1}"))
                                .setCollectedAt(ts)))
                .build();

        handler.handle(NODE_RECORD, message);

        ArgumentCaptor<List<NodeTaskReportSink.HostReport>> captor = listCaptor();
        verify(sink).hostBatch(eq(NODE_RECORD), eq("task-1"), captor.capture());
        NodeTaskReportSink.HostReport host = captor.getValue().get(0);
        assertEquals("10.0.0.5", host.ip());
        assertEquals("db-01", host.hostname());
        assertEquals("ssh", host.source());
        assertEquals("{\"schema_version\":1}", host.payloadJson());
        assertEquals(NOW, host.collectedAt());
    }

    @Test
    void hostBatchHandlerMapsMultipleRecordsAndKeepsMissingCollectedAtNull() {
        HostBatchHandler handler = new HostBatchHandler(sink);
        NodeMessage message = NodeMessage.newBuilder()
                .setHostBatch(HostBatch.newBuilder().setTaskId("task-2")
                        .addHosts(HostRecord.newBuilder().setIp("10.0.0.5").setHostname("db-01").setSource("ssh")
                                .setPayloadJson(ByteString.copyFromUtf8("{\"schema_version\":1}"))
                                .setCollectedAt(NOW.getEpochSecond()))
                        .addHosts(HostRecord.newBuilder().setIp("10.0.0.6").setSource("winrm")
                                .setPayloadJson(ByteString.copyFromUtf8("{}"))))
                .build();

        handler.handle(NODE_RECORD, message);

        ArgumentCaptor<List<NodeTaskReportSink.HostReport>> captor = listCaptor();
        verify(sink).hostBatch(eq(NODE_RECORD), eq("task-2"), captor.capture());
        List<NodeTaskReportSink.HostReport> hosts = captor.getValue();
        assertEquals(2, hosts.size());
        assertEquals("10.0.0.5", hosts.get(0).ip());
        assertEquals(NOW, hosts.get(0).collectedAt());
        assertEquals("10.0.0.6", hosts.get(1).ip());
        assertEquals("winrm", hosts.get(1).source());
        assertNull(hosts.get(1).collectedAt());
    }

    @Test
    void connectionBatchHandlerMapsConnection() {
        ConnectionBatchHandler handler = new ConnectionBatchHandler(sink);
        assertTrue(handler.supports(NodeMessage.BodyCase.CONNECTION_BATCH));
        long ts = NOW.getEpochSecond();
        NodeMessage message = NodeMessage.newBuilder()
                .setConnectionBatch(ConnectionBatch.newBuilder()
                        .addItems(com.cma.node.v1.Connection.newBuilder().setSrcIp("10.0.0.5")
                                .setDstIp("10.0.0.9").setDstPort(3306).setProcess("java")
                                .setFirstSeen(ts - 10).setLastSeen(ts).setCount(3)
                                .setProtocol("udp").addProcessArgs("java").addProcessArgs("-jar")))
                .build();

        handler.handle(NODE_RECORD, message);

        ArgumentCaptor<List<NodeTaskReportSink.ConnectionReport>> captor = listCaptor();
        verify(sink).connectionBatch(eq(NODE_RECORD), captor.capture());
        NodeTaskReportSink.ConnectionReport item = captor.getValue().get(0);
        assertEquals("10.0.0.5", item.srcIp());
        assertEquals("10.0.0.9", item.dstIp());
        assertEquals(3306, item.dstPort());
        assertEquals("java", item.process());
        assertEquals(Instant.ofEpochSecond(ts - 10), item.firstSeen());
        assertEquals(Instant.ofEpochSecond(ts), item.lastSeen());
        assertEquals(3, item.count());
        assertEquals("udp", item.protocol());
        assertEquals(List.of("java", "-jar"), item.processArgs());
    }

    @Test
    void handlersIgnoreUnrelatedMessages() {
        NodeMessage heartbeat = NodeMessage.newBuilder()
                .setHeartbeat(com.cma.node.v1.Heartbeat.newBuilder().setTs(1)).build();
        new TaskEventHandler(sink).handle(NODE_RECORD, heartbeat);
        new HostBatchHandler(sink).handle(NODE_RECORD, heartbeat);
        new ConnectionBatchHandler(sink).handle(NODE_RECORD, heartbeat);
        verifyNoInteractions(sink);
    }

    @SuppressWarnings("unchecked")
    private static <T> ArgumentCaptor<List<T>> listCaptor() {
        return ArgumentCaptor.forClass(List.class);
    }
}
