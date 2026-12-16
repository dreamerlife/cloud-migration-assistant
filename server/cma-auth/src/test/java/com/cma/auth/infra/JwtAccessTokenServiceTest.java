package com.cma.auth.infra;

import com.cma.auth.domain.CmaPrincipal;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 访问令牌签发与校验：有效、过期、被篡改、密钥不符与弱密钥 */
class JwtAccessTokenServiceTest {

    private static final String SECRET = "unit-test-secret-key-with-at-least-32-bytes";
    private static final String OTHER_SECRET = "another-test-secret-key-with-32-bytes-plus";
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    private static final CmaPrincipal PRINCIPAL =
            new CmaPrincipal(UUID.randomUUID(), UUID.randomUUID(), "user@example.com");

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private JwtAccessTokenService service(String secret, Duration ttl) {
        return new JwtAccessTokenService(secret, ttl, clock);
    }

    @Test
    void issueAndParseRoundTrip() {
        JwtAccessTokenService jwt = service(SECRET, Duration.ofMinutes(15));
        Optional<CmaPrincipal> parsed = jwt.parse(jwt.issue(PRINCIPAL));
        assertEquals(Optional.of(PRINCIPAL), parsed);
    }

    @Test
    void accessTokenTtlIsFifteenMinutes() {
        assertEquals(900, service(SECRET, Duration.ofMinutes(15)).accessTokenTtlSeconds());
    }

    @Test
    void expiredTokenRejected() {
        JwtAccessTokenService jwt = service(SECRET, Duration.ofSeconds(-60));
        assertTrue(jwt.parse(jwt.issue(PRINCIPAL)).isEmpty());
    }

    @Test
    void tokenSignedWithOtherSecretRejected() {
        String token = service(OTHER_SECRET, Duration.ofMinutes(15)).issue(PRINCIPAL);
        assertTrue(service(SECRET, Duration.ofMinutes(15)).parse(token).isEmpty());
    }

    @Test
    void tamperedTokenRejected() {
        JwtAccessTokenService jwt = service(SECRET, Duration.ofMinutes(15));
        String token = jwt.issue(PRINCIPAL);
        // 篡改签名段首字符：必然改变签名数据位，避免末位 base64url 填充位导致篡改无效或原位等于新字符
        int signatureStart = token.lastIndexOf('.') + 1;
        char replacement = token.charAt(signatureStart) == 'A' ? 'B' : 'A';
        String tampered = token.substring(0, signatureStart) + replacement + token.substring(signatureStart + 1);
        assertNotEquals(token, tampered);
        assertTrue(jwt.parse(tampered).isEmpty());
    }

    @Test
    void malformedTokenRejected() {
        JwtAccessTokenService jwt = service(SECRET, Duration.ofMinutes(15));
        assertTrue(jwt.parse("not-a-jwt").isEmpty());
        assertTrue(jwt.parse("").isEmpty());
        assertTrue(jwt.parse(null).isEmpty());
    }

    @Test
    void weakSecretRejectedAtStartup() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service("too-short", Duration.ofMinutes(15)));
        assertTrue(e.getMessage().contains("CMA_JWT_SECRET"));
        assertThrows(IllegalStateException.class, () -> service(null, Duration.ofMinutes(15)));
    }
}
