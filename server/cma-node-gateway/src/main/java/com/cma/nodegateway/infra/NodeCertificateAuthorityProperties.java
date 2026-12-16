package com.cma.nodegateway.infra;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;

/**
 * 内置 CA 配置（cma.node-gateway.ca）。
 * certificate / private-key 显式配置时直接加载；否则在 directory 下自动生成并持久化，
 * 私有化部署应显式配置并备份 CA 私钥。
 */
@ConfigurationProperties("cma.node-gateway.ca")
public record NodeCertificateAuthorityProperties(
        @DefaultValue("") String certificate,
        @DefaultValue("") String privateKey,
        @DefaultValue("./data/ca") String directory,
        @DefaultValue("true") boolean autoGenerate) {

    public Path certificatePath() {
        return Path.of(certificate);
    }

    public Path privateKeyPath() {
        return Path.of(privateKey);
    }

    public Path directoryPath() {
        return Path.of(directory);
    }

    public boolean configured() {
        return certificate != null && !certificate.isBlank() && privateKey != null && !privateKey.isBlank();
    }

    /** 不输出私钥路径以外的敏感信息 */
    @Override
    public String toString() {
        return "NodeCertificateAuthorityProperties[certificate=" + certificate + ", directory=" + directory
                + ", autoGenerate=" + autoGenerate + "]";
    }
}
