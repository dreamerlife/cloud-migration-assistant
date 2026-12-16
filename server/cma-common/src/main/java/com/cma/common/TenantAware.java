package com.cma.common;

import java.util.UUID;

/**
 * 携带租户与用户标识的认证主体。接入层据此写入 {@link TenantContext}，
 * 使 cma-platform 的租户过滤器不依赖具体模块的认证实现。
 */
public interface TenantAware {

    UUID tenantId();

    UUID userId();
}
