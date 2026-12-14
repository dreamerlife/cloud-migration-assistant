package com.cma.common;

/** 当前请求的租户与用户，由接入层写入，业务代码只读（架构 5.4） */
public final class TenantContext {

    private static final ThreadLocal<String> TENANT = new ThreadLocal<>();
    private static final ThreadLocal<String> USER = new ThreadLocal<>();

    private TenantContext() {}

    public static void set(String tenantId, String userId) { TENANT.set(tenantId); USER.set(userId); }

    public static String tenantId() { return TENANT.get(); }

    public static String userId() { return USER.get(); }

    public static void clear() { TENANT.remove(); USER.remove(); }
}
