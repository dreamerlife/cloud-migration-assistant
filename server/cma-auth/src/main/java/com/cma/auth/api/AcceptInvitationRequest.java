package com.cma.auth.api;

import jakarta.validation.constraints.NotBlank;

/**
 * 接受邀请并设置密码（T1-05）。
 *
 * @param password 新密码，至少 8 位
 */
public record AcceptInvitationRequest(@NotBlank(message = "不能为空") String password) {}
