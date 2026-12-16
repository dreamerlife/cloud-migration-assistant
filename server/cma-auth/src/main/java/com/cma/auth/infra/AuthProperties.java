package com.cma.auth.infra;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 认证配置（cma.auth.*）。jwt-secret 必须由环境变量注入，不在代码与镜像中保存密钥；
 * 缺失或短于 32 字节时启动失败，避免使用弱密钥签发令牌。
 */
@ConfigurationProperties(prefix = "cma.auth")
public class AuthProperties {

    /** HS256 签名密钥，至少 32 字节 */
    private String jwtSecret = "";
    /** 访问令牌有效期 */
    private Duration accessTokenTtl = Duration.ofMinutes(15);
    /** 刷新令牌有效期 */
    private Duration refreshTokenTtl = Duration.ofDays(7);

    public String getJwtSecret() { return jwtSecret; }

    public void setJwtSecret(String jwtSecret) { this.jwtSecret = jwtSecret; }

    public Duration getAccessTokenTtl() { return accessTokenTtl; }

    public void setAccessTokenTtl(Duration accessTokenTtl) { this.accessTokenTtl = accessTokenTtl; }

    public Duration getRefreshTokenTtl() { return refreshTokenTtl; }

    public void setRefreshTokenTtl(Duration refreshTokenTtl) { this.refreshTokenTtl = refreshTokenTtl; }
}
