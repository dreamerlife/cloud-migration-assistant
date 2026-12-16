package com.cma.nodegateway.infra.grpc;

import com.cma.nodegateway.TestTls;
import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.ProtocolNegotiator;
import com.cma.nodegateway.infra.NodeGatewayConfiguration;
import io.grpc.Server;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NodeGatewayPropertiesTest {

    @Test
    void defaultsAndSetters() {
        NodeGatewayProperties properties = new NodeGatewayProperties();
        assertEquals(30, properties.getHeartbeatSeconds());
        assertFalse(properties.getTls().isEnabled());
        assertEquals("", properties.getTls().getCertificateChain());
        assertEquals("", properties.getTls().getPrivateKey());
        assertEquals("", properties.getTls().getTrustStore());

        properties.setHeartbeatSeconds(15);
        NodeGatewayProperties.Tls tls = new NodeGatewayProperties.Tls();
        tls.setEnabled(true);
        tls.setCertificateChain("a");
        tls.setPrivateKey("b");
        tls.setTrustStore("c");
        properties.setTls(tls);
        assertEquals(15, properties.getHeartbeatSeconds());
        assertTrue(properties.getTls().isEnabled());
        assertEquals("a", properties.getTls().getCertificateChain());
        assertEquals("b", properties.getTls().getPrivateKey());
        assertEquals("c", properties.getTls().getTrustStore());
    }

    @Test
    void requireFilesRejectsMissingBlankAndUnreadable() {
        NodeGatewayProperties.Tls tls = new NodeGatewayProperties.Tls();
        assertThrows(IllegalStateException.class, tls::requireCertificateChain);
        assertThrows(IllegalStateException.class, tls::requirePrivateKey);
        assertThrows(IllegalStateException.class, tls::requireTrustStore);
        tls.setCertificateChain("  ");
        assertThrows(IllegalStateException.class, tls::requireCertificateChain);
        tls.setCertificateChain("/nonexistent/cert.pem");
        tls.setPrivateKey("/nonexistent/key.pem");
        tls.setTrustStore(null);
        assertThrows(IllegalStateException.class, tls::requireCertificateChain);
        assertThrows(IllegalStateException.class, tls::requirePrivateKey);
        assertThrows(IllegalStateException.class, tls::requireTrustStore);
    }

    @Test
    void requireFilesReturnsReadablePaths() {
        NodeGatewayProperties.Tls tls = new NodeGatewayProperties.Tls();
        tls.setCertificateChain(TestTls.serverCert().toString());
        tls.setPrivateKey(TestTls.serverKey().toString());
        tls.setTrustStore(TestTls.ca().toString());
        assertEquals(TestTls.serverCert(), tls.requireCertificateChain());
        assertEquals(TestTls.serverKey(), tls.requirePrivateKey());
        assertEquals(TestTls.ca(), tls.requireTrustStore());
    }

    @Test
    void applyTlsBuildsServerAndRejectsWrongBuilderOrBadMaterial() {
        NettyServerBuilder builder = NettyServerBuilder.forPort(0);
        NodeGatewayConfiguration.applyTls(builder, TestTls.serverCert(), TestTls.serverKey(), TestTls.ca());
        Server server = builder.build();
        server.shutdownNow();

        InProcessServerBuilder inProcess = InProcessServerBuilder.forName("tls-check");
        assertThrows(IllegalStateException.class, () -> NodeGatewayConfiguration.applyTls(
                inProcess, TestTls.serverCert(), TestTls.serverKey(), TestTls.ca()));

        Path missing = Path.of("/nonexistent/file.pem");
        assertThrows(IllegalStateException.class, () -> NodeGatewayConfiguration.applyTls(
                NettyServerBuilder.forPort(0), missing, TestTls.serverKey(), TestTls.ca()));
        assertThrows(IllegalStateException.class, () -> NodeGatewayConfiguration.applyTls(
                NettyServerBuilder.forPort(0), TestTls.serverCert(), TestTls.ca(), TestTls.serverKey()));
    }

    @Test
    void configurationRegistersBeansAndTlsConfigurerOnlyWhenEnabled() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(NodeGatewayConfiguration.class);
        runner.run(context -> {
            assertNotNull(context.getBean(ProtocolNegotiator.class));
            assertNotNull(context.getBean(NodeSessionRegistry.class));
            assertTrue(context.getBeansOfType(
                    net.devh.boot.grpc.server.serverfactory.GrpcServerConfigurer.class).isEmpty());
        });
        runner.withPropertyValues(
                        "cma.node-gateway.heartbeat-seconds=20",
                        "cma.node-gateway.tls.enabled=true",
                        "cma.node-gateway.tls.certificate-chain=" + TestTls.serverCert(),
                        "cma.node-gateway.tls.private-key=" + TestTls.serverKey(),
                        "cma.node-gateway.tls.trust-store=" + TestTls.ca())
                .run(context -> {
                    assertEquals(20, context.getBean(NodeGatewayProperties.class).getHeartbeatSeconds());
                    assertEquals(1, context.getBeansOfType(
                            net.devh.boot.grpc.server.serverfactory.GrpcServerConfigurer.class).size());
                });
    }

    @Test
    void serviceRejectsCallWithoutClientCertificateContext() {
        NodeConnectService service = new NodeConnectService(new NodeSessionRegistry(),
                ProtocolNegotiator.current(), org.mockito.Mockito.mock(
                        com.cma.nodegateway.app.NodeRegistryService.class), new NodeGatewayProperties());
        AtomicReference<Throwable> error = new AtomicReference<>();
        StreamObserver<com.cma.node.v1.NodeMessage> request = service.connect(
                new StreamObserver<>() {
                    @Override
                    public void onNext(com.cma.node.v1.ConsoleMessage value) {
                    }

                    @Override
                    public void onError(Throwable t) {
                        error.set(t);
                    }

                    @Override
                    public void onCompleted() {
                    }
                });
        assertNotNull(error.get());
        assertEquals(io.grpc.Status.Code.UNAUTHENTICATED, io.grpc.Status.fromThrowable(error.get()).getCode());
        request.onNext(com.cma.node.v1.NodeMessage.newBuilder().build());
        request.onError(new RuntimeException("client cancelled"));
        request.onCompleted();
    }
}
