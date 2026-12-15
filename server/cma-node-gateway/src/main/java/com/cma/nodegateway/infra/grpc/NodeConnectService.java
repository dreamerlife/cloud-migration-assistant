package com.cma.nodegateway.infra.grpc;

import com.cma.node.v1.Ack;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.Hello;
import com.cma.node.v1.NodeMessage;
import com.cma.node.v1.NodeServiceGrpc;
import com.cma.node.v1.Welcome;
import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.NodeSession;
import com.cma.nodegateway.domain.ProtocolNegotiator;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;

import java.time.Instant;
import java.util.Optional;

/**
 * NodeService.Connect 双向流服务端（T0-06）：Hello/Welcome 协议协商、心跳应答、序号 Ack、
 * 单节点单活跃流（重连时替换并关闭旧流）。任务下发与持久化在后续任务接入。
 */
@GrpcService
public class NodeConnectService extends NodeServiceGrpc.NodeServiceImplBase {

    private final NodeSessionRegistry registry;
    private final ProtocolNegotiator negotiator;
    private final int heartbeatSeconds;

    public NodeConnectService(NodeSessionRegistry registry, ProtocolNegotiator negotiator,
            NodeGatewayProperties properties) {
        this.registry = registry;
        this.negotiator = negotiator;
        this.heartbeatSeconds = properties.getHeartbeatSeconds();
    }

    @Override
    public StreamObserver<NodeMessage> connect(StreamObserver<ConsoleMessage> responseObserver) {
        if (ClientCertificateInterceptor.CLIENT_COMMON_NAME.get() == null) {
            responseObserver.onError(Status.UNAUTHENTICATED
                    .withDescription("mTLS client certificate required").asRuntimeException());
            return new StreamObserver<>() {
                @Override
                public void onNext(NodeMessage value) {
                }

                @Override
                public void onError(Throwable t) {
                }

                @Override
                public void onCompleted() {
                }
            };
        }
        ConnectStream stream = new ConnectStream(responseObserver);
        if (responseObserver instanceof ServerCallStreamObserver<ConsoleMessage> serverObserver) {
            serverObserver.setOnCancelHandler(stream::onCancel);
        }
        return stream;
    }

    /** 单条双向流的服务端状态；所有观察者调用都在对象锁内串行执行。 */
    private final class ConnectStream implements StreamObserver<NodeMessage> {

        private final StreamObserver<ConsoleMessage> observer;
        private NodeSession session;
        private NodeSessionRegistry.Entry entry;
        private boolean finished;

        private ConnectStream(StreamObserver<ConsoleMessage> observer) {
            this.observer = observer;
        }

        @Override
        public synchronized void onNext(NodeMessage message) {
            if (finished) {
                return;
            }
            if (session == null) {
                handleHello(message);
                return;
            }
            if (message.getBodyCase() == NodeMessage.BodyCase.HELLO) {
                failLocked(Status.INVALID_ARGUMENT.withDescription("hello already received"));
                return;
            }
            Instant now = Instant.now();
            session.touch(now);
            if (message.hasHeartbeat()) {
                session.onHeartbeat(now, message.getHeartbeat().getRunningTasks());
            }
            if (message.getSeq() > 0) {
                session.acknowledge(message.getSeq());
                if (!sendLocked(ConsoleMessage.newBuilder()
                        .setAck(Ack.newBuilder().setSeq(message.getSeq()))
                        .build())) {
                    return;
                }
            }
        }

        private void handleHello(NodeMessage message) {
            if (message.getBodyCase() != NodeMessage.BodyCase.HELLO) {
                failLocked(Status.INVALID_ARGUMENT.withDescription("first message must be hello"));
                return;
            }
            Hello hello = message.getHello();
            if (hello.getNodeId().isBlank()) {
                failLocked(Status.INVALID_ARGUMENT.withDescription("node_id is required"));
                return;
            }
            Optional<String> protocol = negotiator.negotiate(hello.getProtocolsList());
            if (protocol.isEmpty()) {
                failLocked(Status.FAILED_PRECONDITION.withDescription(
                        "unsupported protocol; server supports " + negotiator.supported()));
                return;
            }
            NodeSession newSession = new NodeSession(hello.getNodeId(), hello.getMode().name(),
                    hello.getVersion(), protocol.get(), Instant.now());
            NodeSessionRegistry.Registration registration = registry.register(newSession, this::supersede);
            this.session = newSession;
            this.entry = registration.current();
            registration.replaced().ifPresent(previous -> {
                try {
                    previous.closer().run();
                } catch (RuntimeException ignored) {
                    // 旧连接关闭失败不影响新会话
                }
            });
            ConsoleMessage welcome = ConsoleMessage.newBuilder()
                    .setWelcome(Welcome.newBuilder()
                            .setProtocol(protocol.get())
                            .setHeartbeatSeconds(heartbeatSeconds))
                    .build();
            sendLocked(welcome);
        }

        @Override
        public synchronized void onError(Throwable t) {
            if (finished) {
                return;
            }
            finished = true;
            unregisterLocked();
        }

        @Override
        public synchronized void onCompleted() {
            if (finished) {
                return;
            }
            finished = true;
            try {
                observer.onCompleted();
            } catch (RuntimeException ignored) {
                // 连接已断开时 gRPC 可能抛出
            }
            unregisterLocked();
        }

        private synchronized void onCancel() {
            if (finished) {
                return;
            }
            finished = true;
            unregisterLocked();
        }

        /** 同一节点建立新连接时关闭旧流。 */
        private synchronized void supersede() {
            failLocked(Status.ABORTED.withDescription("superseded by a new connection"));
        }

        private void failLocked(Status status) {
            if (finished) {
                return;
            }
            finished = true;
            try {
                observer.onError(status.asRuntimeException());
            } catch (RuntimeException ignored) {
                // 连接已断开时 gRPC 可能抛出
            }
            unregisterLocked();
        }

        private boolean sendLocked(ConsoleMessage message) {
            if (finished) {
                return false;
            }
            try {
                observer.onNext(message);
                return true;
            } catch (RuntimeException ignored) {
                finished = true;
                unregisterLocked();
                return false;
            }
        }

        private void unregisterLocked() {
            if (session != null && entry != null) {
                registry.unregister(session.getNodeId(), entry);
            }
        }
    }
}
