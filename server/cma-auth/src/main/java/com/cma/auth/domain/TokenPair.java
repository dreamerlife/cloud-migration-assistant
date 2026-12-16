package com.cma.auth.domain;

/** 一次登录或刷新签发的令牌对；expiresInSeconds 为访问令牌剩余有效秒数 */
public record TokenPair(String accessToken, String refreshToken, long expiresInSeconds) {}
