package com.cma.auth.api;

import com.cma.auth.domain.AuthUser;
import com.cma.common.AdminLevel;

import java.util.UUID;

/** 账号信息；不含密码与锁定状态。adminLevel 为空表示普通账号 */
public record UserResponse(UUID id, UUID tenantId, String email, String name, AdminLevel adminLevel,
                           boolean customerAccount) {

    public static UserResponse from(AuthUser user) {
        return new UserResponse(user.id(), user.tenantId(), user.email(), user.name(), user.adminLevel(), user.customerAccount());
    }
}
