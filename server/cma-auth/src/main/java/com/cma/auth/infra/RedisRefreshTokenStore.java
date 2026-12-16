package com.cma.auth.infra;

import com.cma.auth.domain.RefreshTokenStore;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * 刷新令牌存 Redis（架构 5.3：会话用 Redis，不做持久化依赖）。
 * 令牌为 32 字节随机串，Redis 只保存 SHA-256 摘要，键 7 天后自动过期；
 * 刷新时一次性消费（轮换），退出登录时删除。
 */
@Component
public class RedisRefreshTokenStore implements RefreshTokenStore {

    static final String KEY_PREFIX = "cma:refresh:";
    private static final int TOKEN_BYTES = 32;
    private static final String FIELD_SEPARATOR = "|";

    private final SecureRandom random = new SecureRandom();
    private final StringRedisTemplate redis;
    private final Duration ttl;

    public RedisRefreshTokenStore(StringRedisTemplate redis, AuthProperties properties) {
        this.redis = redis;
        this.ttl = properties.getRefreshTokenTtl();
    }

    @Override
    public String issue(UUID userId, UUID tenantId) {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        redis.opsForValue().set(key(token), userId + FIELD_SEPARATOR + tenantId, ttl);
        return token;
    }

    @Override
    public Optional<Session> consume(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String value = redis.opsForValue().getAndDelete(key(token));
        if (value == null) {
            return Optional.empty();
        }
        String[] parts = value.split("\\" + FIELD_SEPARATOR, 2);
        if (parts.length != 2) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Session(UUID.fromString(parts[0]), UUID.fromString(parts[1])));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Override
    public void revoke(String token) {
        if (token != null && !token.isBlank()) {
            redis.delete(key(token));
        }
    }

    private static String key(String token) {
        return KEY_PREFIX + sha256Hex(token);
    }

    private static String sha256Hex(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
