package com.cma.auth.infra;

import com.cma.auth.domain.RefreshTokenStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 刷新令牌存 Redis：只保存摘要、7 天过期、刷新时一次性消费 */
@ExtendWith(MockitoExtension.class)
class RedisRefreshTokenStoreTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();

    @Mock
    private StringRedisTemplate redis;
    @Mock
    private ValueOperations<String, String> valueOps;

    private RedisRefreshTokenStore store;

    @BeforeEach
    void setUp() {
        // 吊销与空令牌用例不访问 valueOps，用 lenient 避免 UnnecessaryStubbing
        lenient().when(redis.opsForValue()).thenReturn(valueOps);
        AuthProperties properties = new AuthProperties();
        properties.setRefreshTokenTtl(Duration.ofDays(7));
        store = new RedisRefreshTokenStore(redis, properties);
    }

    @Test
    void issueStoresHashedKeyWithTtl() {
        String token = store.issue(USER_ID, TENANT_ID);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(key.capture(), eq(USER_ID + "|" + TENANT_ID), eq(Duration.ofDays(7)));
        assertTrue(key.getValue().startsWith(RedisRefreshTokenStore.KEY_PREFIX));
        assertFalse(key.getValue().contains(token), "Redis 键只能是令牌摘要，不能包含令牌本身");
        assertNotEquals(token, key.getValue());
    }

    @Test
    void issuedTokensAreUnique() {
        assertNotEquals(store.issue(USER_ID, TENANT_ID), store.issue(USER_ID, TENANT_ID));
    }

    @Test
    void consumeReturnsSessionAndDeletesKey() {
        when(valueOps.getAndDelete(anyString())).thenReturn(USER_ID + "|" + TENANT_ID);

        Optional<RefreshTokenStore.Session> session = store.consume("token");

        assertEquals(Optional.of(new RefreshTokenStore.Session(USER_ID, TENANT_ID)), session);
        verify(valueOps).getAndDelete(anyString());
    }

    @Test
    void consumeUnknownTokenReturnsEmpty() {
        when(valueOps.getAndDelete(anyString())).thenReturn(null);

        assertTrue(store.consume("token").isEmpty());
    }

    @Test
    void consumeBlankTokenSkipsRedis() {
        assertTrue(store.consume(null).isEmpty());
        assertTrue(store.consume("  ").isEmpty());
        verify(valueOps, never()).getAndDelete(anyString());
    }

    @Test
    void consumeMalformedValueReturnsEmpty() {
        when(valueOps.getAndDelete(anyString())).thenReturn("no-separator");
        assertTrue(store.consume("token").isEmpty());

        when(valueOps.getAndDelete(anyString())).thenReturn("not-a-uuid|" + TENANT_ID);
        assertTrue(store.consume("token").isEmpty());
    }

    @Test
    void revokeDeletesKey() {
        store.revoke("token");

        verify(redis).delete(anyString());
    }

    @Test
    void revokeBlankTokenSkipsRedis() {
        store.revoke(null);
        store.revoke("");

        verify(redis, never()).delete(anyString());
    }
}
