package com.cma.nodegateway.infra.grpc;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import com.cma.node.v1.Ack;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.Heartbeat;
import com.cma.node.v1.Hello;
import com.cma.node.v1.NodeMessage;
import com.cma.node.v1.NodeMode;
import com.cma.node.v1.NodeServiceGrpc;
import com.cma.node.v1.Welcome;
import com.cma.nodegateway.TestTls;
import com.cma.nodegateway.app.NodeRegistryService;
import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeSession;
import com.cma.nodegateway.domain.ProtocolNegotiator;
import com.cma.nodegateway.infra.NodeGatewayConfiguration;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContext;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** T0-06、T1-08：gRPC 双向流经 mTLS 的端到端验证（协议协商、心跳、Ack、重连替换）。 */
class NodeConnectServiceMtlsTest {

    private static final long TIMEOUT_SECONDS = 5;

    private final List<ManagedChannel> channels = new ArrayList<>();
    private NodeSessionRegistry registry;
    private NodeRegistryService nodeRegistry;
    private Server server;
    private UUID tenantId;
    private final List<String> seenTenants = new ArrayList<>();
    private final List<String> seenUsers = new ArrayList<>();

    @BeforeEach
    void startServer() throws Exception {
        registry = new NodeSessionRegistry();
        NodeGatewayProperties properties = new NodeGatewayProperties();
        properties.setHeartbeatSeconds(30);
        nodeRegistry = Mockito.mock(NodeRegistryService.class);
        tenantId = UUID.randomUUID();
        NodeRecord registered = new NodeRecord(UUID.randomUUID(), tenantId, UUID.randomUUID(), "collect",
                "node-1", null, "serial", Instant.now().plus(Duration.ofDays(365)), Instant.now(), null, 0, null);
        Mockito.when(nodeRegistry.resolveTenant(Mockito.anyString(), Mockito.anyString())).thenReturn(tenantId);
        Mockito.when(nodeRegistry.authenticate(Mockito.anyString(), Mockito.anyString())).thenAnswer(inv -> {
            recordContext();
            return registered;
        });
        Mockito.doAnswer(inv -> {
            recordContext();
            return null;
        }).when(nodeRegistry).touch(Mockito.any(), Mockito.anyString());
        Mockito.doAnswer(inv -> {
            recordContext();
            return null;
        }).when(nodeRegistry).updateAgentAdvertiseAddr(Mockito.any(), Mockito.anyString());
        Mockito.when(nodeRegistry.accept(Mockito.any(), Mockito.any())).thenAnswer(inv -> {
            recordContext();
            return true;
        });
        NodeConnectService service = new NodeConnectService(registry,
                new ProtocolNegotiator(List.of(ProtocolNegotiator.V1)), nodeRegistry, properties);
        NettyServerBuilder builder = NettyServerBuilder.forPort(0);
        NodeGatewayConfiguration.applyTls(builder, TestTls.serverCert(), TestTls.serverKey(), TestTls.ca());
        server = builder.addService(service)
                .intercept(new ClientCertificateInterceptor())
                .build()
                .start();
    }

    private void recordContext() {
        synchronized (seenTenants) {
            seenTenants.add(TenantContext.tenantId());
            seenUsers.add(TenantContext.userId());
        }
    }

    @AfterEach
    void stopServer() throws Exception {
        for (ManagedChannel channel : channels) {
            channel.shutdownNow();
        }
        channels.clear();
        server.shutdownNow();
        server.awaitTermination(5, TimeUnit.SECONDS);
    }

    private ManagedChannel newChannel(boolean withClientCert) throws Exception {
        var sslBuilder = GrpcSslContexts.forClient().trustManager(TestTls.ca().toFile());
        if (withClientCert) {
            sslBuilder.keyManager(TestTls.clientCert().toFile(), TestTls.clientKey().toFile());
        }
        SslContext sslContext = sslBuilder.build();
        ManagedChannel channel = NettyChannelBuilder.forAddress("localhost", server.getPort())
                .sslContext(sslContext)
                .build();
        channels.add(channel);
        return channel;
    }

    private ClientStream open(ManagedChannel channel) {
        ClientStream stream = new ClientStream();
        stream.request = NodeServiceGrpc.newStub(channel).connect(new StreamObserver<>() {
            @Override
            public void onNext(ConsoleMessage value) {
                stream.inbound.add(value);
            }

            @Override
            public void onError(Throwable t) {
                stream.error.set(t);
                stream.done.countDown();
            }

            @Override
            public void onCompleted() {
                stream.done.countDown();
            }
        });
        return stream;
    }

    private static NodeMessage hello(String nodeId, String... protocols) {
        Hello.Builder hello = Hello.newBuilder()
                .setNodeId(nodeId)
                .setMode(NodeMode.NODE_MODE_COLLECT)
                .setVersion("1.0.0");
        for (String protocol : protocols) {
            hello.addProtocols(protocol);
        }
        return NodeMessage.newBuilder().setHello(hello).build();
    }

    @Test
    void reportsAgentAdvertiseAddrFromHelloUnderNodeContext() throws Exception {
        ClientStream stream = open(newChannel(true));
        stream.request.onNext(helloWithAddr("node-1", "10.0.0.9:8443", ProtocolNegotiator.V1));

        assertEquals(ProtocolNegotiator.V1, next(stream).getWelcome().getProtocol());
        Mockito.verify(nodeRegistry).updateAgentAdvertiseAddr(Mockito.any(), Mockito.eq("10.0.0.9:8443"));
        assertTrue(seenTenants.stream().allMatch(tenantId.toString()::equals));
        assertTrue(seenUsers.stream().allMatch("node-1"::equals));
        stream.request.onCompleted();
        assertTrue(stream.done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    void acceptsLegacyHelloWithoutAgentAdvertiseAddr() throws Exception {
        ClientStream stream = open(newChannel(true));
        stream.request.onNext(hello("node-1", ProtocolNegotiator.V1));

        assertEquals(ProtocolNegotiator.V1, next(stream).getWelcome().getProtocol());
        Mockito.verify(nodeRegistry).updateAgentAdvertiseAddr(Mockito.any(), Mockito.eq(""));
        stream.request.onCompleted();
        assertTrue(stream.done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    private static NodeMessage helloWithAddr(String nodeId, String addr, String... protocols) {
        NodeMessage base = hello(nodeId, protocols);
        return base.toBuilder().setHello(base.getHello().toBuilder().setAgentAdvertiseAddr(addr)).build();
    }

    private static NodeMessage heartbeat(long seq, int runningTasks) {
        return NodeMessage.newBuilder()
                .setSeq(seq)
                .setHeartbeat(Heartbeat.newBuilder().setTs(1765756800L).setRunningTasks(runningTasks))
                .build();
    }

    private static ConsoleMessage next(ClientStream stream) throws InterruptedException {
        ConsoleMessage message = stream.inbound.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (message == null) {
            fail("timed out waiting for console message; error=" + stream.error.get());
        }
        return message;
    }

    private static void awaitTrue(BooleanSupplier condition, String description) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        fail("timed out waiting for " + description);
    }

    @Test
    void handshakeHeartbeatAckAndCleanup() throws Exception {
        ManagedChannel channel = newChannel(true);
        ClientStream stream = open(channel);
        stream.request.onNext(hello("node-1", ProtocolNegotiator.V1));

        ConsoleMessage first = next(stream);
        Welcome welcome = first.getWelcome();
        assertEquals(ProtocolNegotiator.V1, welcome.getProtocol());
        assertEquals(30, welcome.getHeartbeatSeconds());
        assertEquals(false, welcome.getSamplingNegotiated());

        NodeSession session = registry.find("node-1").orElseThrow();
        assertEquals("NODE_MODE_COLLECT", session.getMode());
        assertEquals("1.0.0", session.getVersion());
        assertEquals(ProtocolNegotiator.V1, session.getProtocol());

        stream.request.onNext(heartbeat(1, 2));
        Ack ack1 = next(stream).getAck();
        assertEquals(1, ack1.getSeq());
        assertEquals(2, session.getRunningTasks());

        // 重复序号仍回复 Ack，但不会重复推进已确认序号
        stream.request.onNext(heartbeat(1, 2));
        assertEquals(1, next(stream).getAck().getSeq());
        assertEquals(1, session.getLastAckedSeq());

        stream.request.onNext(heartbeat(2, 0));
        assertEquals(2, next(stream).getAck().getSeq());
        assertEquals(2, session.getLastAckedSeq());

        assertTrue(seenTenants.size() >= 4, "握手、心跳与续签路径都应携带租户上下文");
        assertTrue(seenTenants.stream().allMatch(tenantId.toString()::equals),
                "每次回调都必须在节点所属租户下访问数据库：" + seenTenants);
        assertTrue(seenUsers.stream().allMatch("node-1"::equals),
                "回调上下文中的操作人应为节点标识：" + seenUsers);
        assertNull(TenantContext.tenantId(), "测试线程不应被回调污染");

        stream.request.onCompleted();
        assertTrue(stream.done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertNull(stream.error.get());
        awaitTrue(() -> registry.size() == 0, "session unregistered after completion");
    }

    @Test
    void oldPeerCannotSendSamplingResultsOrConsumeSequenceNumbers() throws Exception {
        ClientStream stream = open(newChannel(true));
        NodeMessage request = hello("node-1", ProtocolNegotiator.V1);
        stream.request.onNext(request.toBuilder().setHello(request.getHello().toBuilder()
                .setSupportsSampling(true)).build());
        assertEquals(false, next(stream).getWelcome().getSamplingNegotiated());
        stream.request.onNext(NodeMessage.newBuilder().setSeq(1)
                .setSamplingReport(com.cma.node.v1.SamplingReport.newBuilder().setRevision(1)).build());
        awaitError(stream, Status.Code.FAILED_PRECONDITION);
        Mockito.verify(nodeRegistry, Mockito.never()).accept(Mockito.any(), Mockito.any());
    }

    @Test
    void samplingRequiresBothPeersAndPositiveSequence() throws Exception {
        Mockito.when(nodeRegistry.supportsSampling()).thenReturn(true);
        ClientStream stream = open(newChannel(true));
        NodeMessage request = hello("node-1", ProtocolNegotiator.V1);
        stream.request.onNext(request.toBuilder().setHello(request.getHello().toBuilder()
                .setSupportsSampling(true)).build());
        assertTrue(next(stream).getWelcome().getSamplingNegotiated());
        NodeMessage report = NodeMessage.newBuilder().setSeq(1)
                .setSamplingReport(com.cma.node.v1.SamplingReport.newBuilder().setSamplingId("s")
                        .setStatus("running").setRevision(1)).build();
        stream.request.onNext(report);
        assertEquals(1, next(stream).getAck().getSeq());
        stream.request.onNext(report.toBuilder().clearSeq().build());
        awaitError(stream, Status.Code.FAILED_PRECONDITION);
        Mockito.verify(nodeRegistry).accept(Mockito.any(), Mockito.eq(report));
    }

    @Test
    void rejectsUnknownNodeDuringHandshake() throws Exception {
        Mockito.when(nodeRegistry.resolveTenant(Mockito.anyString(), Mockito.anyString()))
                .thenThrow(new BizException(ErrorCode.NOT_FOUND, "节点未注册"));
        ManagedChannel channel = newChannel(true);
        ClientStream stream = open(channel);
        stream.request.onNext(hello("node-unknown", ProtocolNegotiator.V1));
        awaitError(stream, Status.Code.NOT_FOUND);
        assertEquals(0, registry.size());
    }

    @Test
    void rejectsUnsupportedProtocol() throws Exception {
        ManagedChannel channel = newChannel(true);
        ClientStream stream = open(channel);
        stream.request.onNext(hello("node-1", "cma.node.v0"));
        awaitError(stream, Status.Code.FAILED_PRECONDITION);
        assertEquals(0, registry.size());
    }

    @Test
    void rejectsMessageBeforeHello() throws Exception {
        ManagedChannel channel = newChannel(true);
        ClientStream stream = open(channel);
        stream.request.onNext(heartbeat(1, 0));
        awaitError(stream, Status.Code.INVALID_ARGUMENT);
        assertEquals(0, registry.size());
    }

    @Test
    void rejectsHelloWithoutNodeId() throws Exception {
        ManagedChannel channel = newChannel(true);
        ClientStream stream = open(channel);
        stream.request.onNext(hello("", ProtocolNegotiator.V1));
        awaitError(stream, Status.Code.INVALID_ARGUMENT);
        assertEquals(0, registry.size());
    }

    @Test
    void rejectsSecondHello() throws Exception {
        ManagedChannel channel = newChannel(true);
        ClientStream stream = open(channel);
        stream.request.onNext(hello("node-1", ProtocolNegotiator.V1));
        assertEquals(ProtocolNegotiator.V1, next(stream).getWelcome().getProtocol());
        stream.request.onNext(hello("node-1", ProtocolNegotiator.V1));
        awaitError(stream, Status.Code.INVALID_ARGUMENT);
        awaitTrue(() -> registry.size() == 0, "session removed after protocol violation");
    }

    @Test
    void reconnectReplacesOldStream() throws Exception {
        ManagedChannel channel = newChannel(true);
        ClientStream first = open(channel);
        first.request.onNext(hello("node-1", ProtocolNegotiator.V1));
        assertEquals(ProtocolNegotiator.V1, next(first).getWelcome().getProtocol());

        ClientStream second = open(channel);
        second.request.onNext(hello("node-1", ProtocolNegotiator.V1));
        assertEquals(ProtocolNegotiator.V1, next(second).getWelcome().getProtocol());

        assertTrue(first.done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertNotNull(first.error.get());
        assertEquals(Status.Code.ABORTED, Status.fromThrowable(first.error.get()).getCode());
        assertEquals(1, registry.size());

        second.request.onNext(heartbeat(1, 1));
        assertEquals(1, next(second).getAck().getSeq());

        second.request.onCompleted();
        assertTrue(second.done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        awaitTrue(() -> registry.size() == 0, "session unregistered after reconnect stream closed");
    }

    @Test
    void clientCancelWithoutCompletionUnregistersSession() throws Exception {
        ManagedChannel channel = newChannel(true);
        ClientStream stream = open(channel);
        stream.request.onNext(hello("node-1", ProtocolNegotiator.V1));
        assertEquals(ProtocolNegotiator.V1, next(stream).getWelcome().getProtocol());
        stream.request.onError(Status.CANCELLED.asRuntimeException());
        awaitTrue(() -> registry.size() == 0, "session removed after client cancel");
    }

    @Test
    void rejectsClientWithoutCertificate() throws Exception {
        ManagedChannel channel = newChannel(false);
        ClientStream stream = open(channel);
        stream.request.onNext(hello("node-1", ProtocolNegotiator.V1));
        assertTrue(stream.done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                "call should fail when client certificate is missing");
        assertNotNull(stream.error.get());
        assertEquals(0, registry.size());
    }

    private static void awaitError(ClientStream stream, Status.Code expected) throws Exception {
        assertTrue(stream.done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "stream should be closed with error");
        assertNotNull(stream.error.get());
        assertEquals(expected, Status.fromThrowable(stream.error.get()).getCode(),
                "error: " + stream.error.get());
    }

    private static final class ClientStream {
        private StreamObserver<NodeMessage> request;
        private final BlockingQueue<ConsoleMessage> inbound = new LinkedBlockingQueue<>();
        private final CountDownLatch done = new CountDownLatch(1);
        private final AtomicReference<Throwable> error = new AtomicReference<>();
    }
}
