package com.cma.auth.api;

import com.cma.auth.domain.AuthUser;
import com.cma.auth.domain.TokenPair;

/**
 * 登录与刷新返回：访问令牌、刷新令牌与账号信息。
 *
 * @param accessToken  访问令牌，15 分钟有效
 * @param refreshToken 刷新令牌，7 天有效，刷新时轮换
 * @param expiresIn    访问令牌有效秒数
 */
public record TokenResponse(String accessToken, String refreshToken, long expiresIn, UserResponse user) {

    public static TokenResponse of(TokenPair tokens, AuthUser user) {
        return new TokenResponse(tokens.accessToken(), tokens.refreshToken(), tokens.expiresInSeconds(),
                UserResponse.from(user));
    }
}
