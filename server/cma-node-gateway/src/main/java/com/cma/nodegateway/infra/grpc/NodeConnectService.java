package com.cma.nodegateway.infra.grpc;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import com.cma.node.v1.Ack;
import com.cma.node.v1.CertRenewResponse;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.Hello;
import com.cma.node.v1.NodeMessage;
import com.cma.node.v1.NodeServiceGrpc;
import com.cma.node.v1.Welcome;
import com.cma.nodegateway.app.NodeRegistryService;
import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.NodeCertificateAuthority;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeSession;
import com.cma.nodegateway.domain.ProtocolNegotiator;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import net.devh.boot.grpc.server.service.GrpcService;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * NodeService.Connect 双向流服务端（T0-06、T1-08）：
 * Hello/Welcome 协议协商、mTLS 证书与节点标识一致性校验、心跳落库、按序号幂等接收上报、
 * 单节点单活跃流（重连时替换并关闭旧流）、证书续签。
 */
@GrpcService
public class NodeConnectService extends NodeServiceGrpc.NodeServiceImplBase {

    private final NodeSessionRegistry registry;
    private final ProtocolNegotiator negotiator;
    private final NodeRegistryService nodeRegistry;
    private final int heartbeatSeconds;

    public NodeConnectService(NodeSessionRegistry registry, ProtocolNegotiator negotiator,
            NodeRegistryService nodeRegistry, NodeGatewayProperties properties) {
        this.registry = registry;
        this.negotiator = negotiator;
        this.nodeRegistry = nodeRegistry;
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
        private NodeRecord node;
        private NodeSessionRegistry.Entry entry;
        private String tenantId;
        private String nodeId;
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
            boolean samplingMessage = message.hasSamplingReport() || (message.hasMetricBatch()
                    && message.getMetricBatch().getPointsList().stream().anyMatch(point -> !point.getSamplingId().isEmpty()));
            if (samplingMessage && (!session.isSamplingNegotiated() || message.getSeq() <= 0)) {
                failLocked(Status.FAILED_PRECONDITION.withDescription("sampling report not negotiated or missing seq"));
                return;
            }
            Instant now = Instant.now();
            session.touch(now);
            if (message.hasHeartbeat()) {
                session.onHeartbeat(now, message.getHeartbeat().getRunningTasks());
            }
            try {
                // gRPC 回调可能切换线程，且线程会被复用：每条消息都显式建立本节点的租户上下文（任务 #14）
                TenantContext.runAs(tenantId, nodeId, () -> {
                    nodeRegistry.touch(node, node.version());
                    if (message.hasCertRenewRequest()) {
                        handleRenew(message.getCertRenewRequest().getCsrPem());
                    } else if (nodeRegistry.accept(node, message)) {
                        session.acknowledge(message.getSeq());
                    }
                });
            } catch (BizException e) {
                failLocked(statusOf(e).withDescription(e.getMessage()));
                return;
            }
            if (message.getSeq() > 0) {
                sendLocked(ConsoleMessage.newBuilder()
                        .setAck(Ack.newBuilder().setSeq(message.getSeq()))
                        .build());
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
            String commonName = ClientCertificateInterceptor.CLIENT_COMMON_NAME.get();
            NodeRecord registered;
            try {
                // 握手时尚无租户上下文：先从节点目录解析租户，再建立上下文鉴权（任务 #14）
                UUID tenant = nodeRegistry.resolveTenant(commonName, hello.getNodeId());
                this.tenantId = tenant.toString();
                this.nodeId = hello.getNodeId();
                registered = TenantContext.callAs(tenantId, nodeId,
                        () -> nodeRegistry.authenticate(commonName, hello.getNodeId()));
            } catch (BizException e) {
                failLocked(statusOf(e).withDescription(e.getMessage()));
                return;
            }
            NodeSession newSession = new NodeSession(hello.getNodeId(), hello.getMode().name(),
                    hello.getVersion(), protocol.get(), Instant.now(),
                    hello.getSupportsSampling() && nodeRegistry.supportsSampling());
            NodeSessionRegistry.Registration registration = registry.register(newSession, this::supersede, this::sendLocked);
            this.session = newSession;
            this.node = registered.withVersion(hello.getVersion());
            this.entry = registration.current();
            try {
                TenantContext.runAs(tenantId, nodeId, () -> {
                    nodeRegistry.touch(registered, hello.getVersion());
                    nodeRegistry.updateAgentAdvertiseAddr(registered, hello.getAgentAdvertiseAddr());
                });
            } catch (BizException e) {
                failLocked(statusOf(e).withDescription(e.getMessage()));
                return;
            }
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
                            .setHeartbeatSeconds(heartbeatSeconds)
                            .setSamplingNegotiated(newSession.isSamplingNegotiated()))
                    .build();
            sendLocked(welcome);
        }

        private void handleRenew(String csrPem) {
            NodeCertificateAuthority.IssuedCertificate certificate = nodeRegistry.renew(node, csrPem);
            sendLocked(ConsoleMessage.newBuilder()
                    .setCertRenewResponse(CertRenewResponse.newBuilder()
                            .setCertificatePem(certificate.certificatePem())
                            .setCaCertificatePem(nodeRegistry.caCertificatePem())
                            .setExpiresAt(certificate.expiresAt().getEpochSecond()))
                    .build());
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

        /** 同一节点建立新连接或会话超时清理时关闭旧流。 */
        private synchronized void supersede() {
            failLocked(Status.ABORTED.withDescription("connection closed by console"));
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

    private static Status statusOf(BizException e) {
        ErrorCode code = e.errorCode();
        return switch (code) {
            case UNAUTHORIZED -> Status.UNAUTHENTICATED;
            case FORBIDDEN -> Status.PERMISSION_DENIED;
            case NOT_FOUND -> Status.NOT_FOUND;
            case BAD_REQUEST -> Status.INVALID_ARGUMENT;
            default -> Status.INTERNAL;
        };
    }
}
