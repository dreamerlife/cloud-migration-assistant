package com.cma.nodegateway.domain;

import java.time.Instant;

/**
 * 内置 CA（架构 7.3）：用节点提交的 CSR 签发节点证书，私钥不离开节点。
 * 证书有效期 1 年，节点在到期前 30 天通过 mTLS 流内续签。
 */
public interface NodeCertificateAuthority {

    /** 节点证书有效期 */
    java.time.Duration CERTIFICATE_TTL = java.time.Duration.ofDays(365);

    /**
     * 签发节点证书。
     *
     * @param csrPem     节点生成的 PKCS#10 CSR（PEM）
     * @param commonName 证书 CN，写入节点标识
     * @return 证书 PEM、序列号与到期时间
     */
    IssuedCertificate sign(String csrPem, String commonName, Instant now);

    /** CA 证书（PEM），随注册与续签响应下发，便于节点轮换 CA */
    String caCertificatePem();

    /** 签发结果 */
    record IssuedCertificate(String certificatePem, String serial, Instant expiresAt) {}
}
