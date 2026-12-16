package com.cma.auth.api;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

import java.util.UUID;

/**
 * 登录请求。邮箱在租户内唯一；同一邮箱存在于多个租户时必须带 tenantId。
 *
 * @param email    登录邮箱
 * @param password 明文密码，仅在本次请求内使用，不记录日志
 * @param tenantId 租户标识，邮箱命中多个租户时必填
 */
public record LoginRequest(
        @NotBlank(message = "不能为空") @Email(message = "格式不正确") String email,
        @NotBlank(message = "不能为空") String password,
        UUID tenantId) {}
