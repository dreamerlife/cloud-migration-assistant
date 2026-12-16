package com.cma.auth.api;

import com.cma.auth.domain.AuthUser;

import java.util.UUID;

/** 账号信息；不含密码与锁定状态 */
public record UserResponse(UUID id, UUID tenantId, String email, String name) {

    public static UserResponse from(AuthUser user) {
        return new UserResponse(user.id(), user.tenantId(), user.email(), user.name());
    }
}
