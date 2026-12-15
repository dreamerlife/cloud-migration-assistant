package com.cma.nodegateway.infra.grpc;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Files;
import java.nio.file.Path;

/** 节点网关配置（application.yml 的 cma.node-gateway）；TLS 材料通过环境变量注入，不随镜像分发。 */
@ConfigurationProperties(prefix = "cma.node-gateway")
public class NodeGatewayProperties {

    /** 心跳间隔（秒），握手时通过 Welcome 下发，节点按此周期发送 Heartbeat。 */
    private int heartbeatSeconds = 30;

    private Tls tls = new Tls();

    public int getHeartbeatSeconds() {
        return heartbeatSeconds;
    }

    public void setHeartbeatSeconds(int heartbeatSeconds) {
        this.heartbeatSeconds = heartbeatSeconds;
    }

    public Tls getTls() {
        return tls;
    }

    public void setTls(Tls tls) {
        this.tls = tls;
    }

    /** 节点 mTLS 配置：证书链、私钥与签发节点证书的 CA；启用时三者必填且可读。 */
    public static class Tls {

        private boolean enabled;
        private String certificateChain = "";
        private String privateKey = "";
        private String trustStore = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getCertificateChain() {
            return certificateChain;
        }

        public void setCertificateChain(String certificateChain) {
            this.certificateChain = certificateChain;
        }

        public String getPrivateKey() {
            return privateKey;
        }

        public void setPrivateKey(String privateKey) {
            this.privateKey = privateKey;
        }

        public String getTrustStore() {
            return trustStore;
        }

        public void setTrustStore(String trustStore) {
            this.trustStore = trustStore;
        }

        /** 校验启用时的 TLS 配置并返回可读文件路径。 */
        public Path requireCertificateChain() {
            return requireFile(certificateChain, "certificate-chain");
        }

        public Path requirePrivateKey() {
            return requireFile(privateKey, "private-key");
        }

        public Path requireTrustStore() {
            return requireFile(trustStore, "trust-store");
        }

        private Path requireFile(String value, String name) {
            if (value == null || value.isBlank()) {
                throw new IllegalStateException("cma.node-gateway.tls." + name + " is required when TLS is enabled");
            }
            Path path = Path.of(value);
            if (!Files.isReadable(path)) {
                throw new IllegalStateException("cma.node-gateway.tls." + name + " is not readable: " + value);
            }
            return path;
        }
    }
}
