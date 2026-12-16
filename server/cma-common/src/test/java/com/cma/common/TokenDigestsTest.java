package com.cma.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 令牌生成与摘要 */
class TokenDigestsTest {

    @Test
    void generatesUrlSafeTokens() {
        String token = TokenDigests.randomToken();

        assertTrue(token.length() >= 43, "32 字节 Base64 编码");
        assertTrue(token.matches("[A-Za-z0-9_-]+"), "URL 安全且无填充");
        assertNotEquals(token, TokenDigests.randomToken());
    }

    @Test
    void hashesTokenDeterministically() {
        String hash = TokenDigests.sha256Hex("token");

        assertEquals(64, hash.length());
        assertEquals(hash, TokenDigests.sha256Hex("token"));
        assertNotEquals(hash, TokenDigests.sha256Hex("other"));
    }

    @Test
    void hashDoesNotContainToken() {
        String token = TokenDigests.randomToken();

        assertTrue(!TokenDigests.sha256Hex(token).contains(token));
    }
}
