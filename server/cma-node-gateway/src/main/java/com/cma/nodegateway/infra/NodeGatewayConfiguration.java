package com.cma.nodegateway.infra;

import com.cma.nodegateway.app.NodeSessionRegistry;
import com.cma.nodegateway.domain.ProtocolNegotiator;
import com.cma.nodegateway.infra.grpc.NodeGatewayProperties;
import io.grpc.ServerBuilder;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth;
import io.grpc.netty.shaded.io.netty.handler.ssl.SslContext;
import net.devh.boot.grpc.server.serverfactory.GrpcServerConfigurer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

/** 节点网关装配：协议协商、会话注册表与 gRPC 服务端 mTLS（T0-06）。 */
@Configuration
@EnableConfigurationProperties({NodeGatewayProperties.class, NodeCertificateAuthorityProperties.class})
public class NodeGatewayConfiguration {

    @Bean
    public ProtocolNegotiator protocolNegotiator() {
        return ProtocolNegotiator.current();
    }

    @Bean
    public NodeSessionRegistry nodeSessionRegistry() {
        return new NodeSessionRegistry();
    }

    /**
     * 启用 cma.node-gateway.tls.enabled 时为 gRPC 服务端配置 TLS 1.2+ 与客户端证书校验（mTLS）。
     * 证书链、私钥、CA 均由环境变量以文件路径注入，不保存在仓库与镜像中。
     */
    @Bean
    @ConditionalOnProperty(prefix = "cma.node-gateway.tls", name = "enabled", havingValue = "true")
    public GrpcServerConfigurer nodeGatewayTlsConfigurer(NodeGatewayProperties properties) {
        NodeGatewayProperties.Tls tls = properties.getTls();
        Path certChain = tls.requireCertificateChain();
        Path privateKey = tls.requirePrivateKey();
        Path trustStore = tls.requireTrustStore();
        return builder -> applyTls(builder, certChain, privateKey, trustStore);
    }

    public static void applyTls(ServerBuilder<?> builder, Path certChain, Path privateKey, Path trustStore) {
        if (!(builder instanceof NettyServerBuilder nettyBuilder)) {
            throw new IllegalStateException("node gateway mTLS requires the Netty gRPC server builder");
        }
        try {
            SslContext sslContext = GrpcSslContexts.forServer(certChain.toFile(), privateKey.toFile())
                    .trustManager(trustStore.toFile())
                    .clientAuth(ClientAuth.REQUIRE)
                    .protocols("TLSv1.3", "TLSv1.2")
                    .build();
            nettyBuilder.sslContext(sslContext);
        } catch (Exception e) {
            throw new IllegalStateException("failed to load node gateway TLS material: " + e.getMessage(), e);
        }
    }
}
