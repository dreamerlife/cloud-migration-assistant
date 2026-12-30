package com.cma.auth.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * 租户（tenant）：平台保留租户（kind=platform）或客户租户（kind=customer）。
 * 平台管理员不自动获得任何客户租户的项目数据权限。
 */
public record Tenant(UUID id, String name, String kind, Instant createdAt) {

    public static final String KIND_PLATFORM = "platform";
    public static final String KIND_CUSTOMER = "customer";

    public boolean isPlatform() {
        return KIND_PLATFORM.equals(kind);
    }

    public boolean isCustomer() {
        return KIND_CUSTOMER.equals(kind);
    }
}
