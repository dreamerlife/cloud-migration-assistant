package com.cma.auth.api;

import jakarta.validation.constraints.NotBlank;

/** 退出登录请求：吊销该刷新令牌 */
public record LogoutRequest(@NotBlank(message = "不能为空") String refreshToken) {}
