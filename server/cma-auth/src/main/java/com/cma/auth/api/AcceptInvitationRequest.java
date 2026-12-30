package com.cma.auth.api;

import jakarta.validation.constraints.NotBlank;

/**
 * 设置密码并直接登录（T1-05）：用于项目成员邀请与账号激活的一次性令牌。
 *
 * @param password 新密码，至少 8 位
 */
public record AcceptInvitationRequest(@NotBlank(message = "不能为空") String password) {}
