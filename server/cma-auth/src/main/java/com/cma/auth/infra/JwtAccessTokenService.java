package com.cma.auth.infra;

import com.cma.auth.domain.AccessTokenIssuer;
import com.cma.auth.domain.CmaPrincipal;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.MalformedClaimException;
import org.jose4j.jwt.NumericDate;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.jose4j.jwt.consumer.JwtConsumer;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.jose4j.keys.HmacKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * 访问令牌：HS256 签名的 JWT，携带用户与租户标识，默认 15 分钟有效。
 * 密钥只来自配置（环境变量），不写入日志；解析失败一律按未认证处理。
 */
@Component
public class JwtAccessTokenService implements AccessTokenIssuer {

    /** HS256 要求密钥不短于 256 位 */
    static final int MIN_SECRET_BYTES = 32;
    private static final String CLAIM_TENANT = "tid";
    private static final String CLAIM_EMAIL = "email";
    private static final int ALLOWED_CLOCK_SKEW_SECONDS = 30;

    private final HmacKey key;
    private final Duration ttl;
    private final Clock clock;

    @Autowired
    public JwtAccessTokenService(AuthProperties properties, Clock clock) {
        this(properties.getJwtSecret(), properties.getAccessTokenTtl(), clock);
    }

    JwtAccessTokenService(String secret, Duration ttl, Clock clock) {
        byte[] secretBytes = secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8);
        if (secretBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "cma.auth.jwt-secret 未配置或短于 32 字节，请通过环境变量 CMA_JWT_SECRET 注入");
        }
        this.key = new HmacKey(secretBytes);
        this.ttl = ttl;
        this.clock = clock;
    }

    @Override
    public String issue(CmaPrincipal principal) {
        try {
            Instant now = clock.instant();
            JwtClaims claims = new JwtClaims();
            claims.setSubject(principal.userId().toString());
            claims.setClaim(CLAIM_TENANT, principal.tenantId().toString());
            claims.setClaim(CLAIM_EMAIL, principal.email());
            claims.setIssuedAt(NumericDate.fromMilliseconds(now.toEpochMilli()));
            claims.setExpirationTime(NumericDate.fromMilliseconds(now.plus(ttl).toEpochMilli()));

            JsonWebSignature jws = new JsonWebSignature();
            jws.setAlgorithmHeaderValue(AlgorithmIdentifiers.HMAC_SHA256);
            jws.setHeader("typ", "JWT");
            jws.setPayload(claims.toJson());
            jws.setKey(key);
            return jws.getCompactSerialization();
        } catch (Exception e) {
            throw new IllegalStateException("签发访问令牌失败", e);
        }
    }

    @Override
    public Optional<CmaPrincipal> parse(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            JwtConsumer consumer = new JwtConsumerBuilder()
                    .setVerificationKey(key)
                    .setRequireExpirationTime()
                    .setRequireSubject()
                    .setAllowedClockSkewInSeconds(ALLOWED_CLOCK_SKEW_SECONDS)
                    .setEvaluationTime(NumericDate.fromMilliseconds(clock.millis()))
                    .build();
            JwtClaims claims = consumer.processToClaims(token);
            return Optional.of(new CmaPrincipal(
                    UUID.fromString(claims.getSubject()),
                    UUID.fromString(claims.getClaimValue(CLAIM_TENANT, String.class)),
                    claims.getClaimValue(CLAIM_EMAIL, String.class)));
        } catch (InvalidJwtException | MalformedClaimException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Override
    public long accessTokenTtlSeconds() {
        return ttl.toSeconds();
    }
}
