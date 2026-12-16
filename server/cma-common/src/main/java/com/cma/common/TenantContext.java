package com.cma.common;

import java.util.function.Supplier;

/** 当前请求的租户与用户，由接入层写入，业务代码只读（架构 5.4） */
public final class TenantContext {

    private static final ThreadLocal<String> TENANT = new ThreadLocal<>();
    private static final ThreadLocal<String> USER = new ThreadLocal<>();

    private TenantContext() {}

    public static void set(String tenantId, String userId) { TENANT.set(tenantId); USER.set(userId); }

    public static String tenantId() { return TENANT.get(); }

    public static String userId() { return USER.get(); }

    public static void clear() { TENANT.remove(); USER.remove(); }

    /**
     * 在指定租户下执行动作并返回结果，结束后恢复调用前的上下文（任务 #14）。
     * 用于无请求上下文的路径（gRPC 回调、定时任务）显式建立租户，避免线程复用时串租户。
     */
    public static <T> T callAs(String tenantId, String userId, Supplier<T> action) {
        String previousTenant = TENANT.get();
        String previousUser = USER.get();
        set(tenantId, userId);
        try {
            return action.get();
        } finally {
            restore(previousTenant, previousUser);
        }
    }

    /** 在指定租户下执行动作，结束后恢复调用前的上下文（任务 #14） */
    public static void runAs(String tenantId, String userId, Runnable action) {
        callAs(tenantId, userId, () -> {
            action.run();
            return null;
        });
    }

    private static void restore(String tenantId, String userId) {
        if (tenantId == null) {
            TENANT.remove();
        } else {
            TENANT.set(tenantId);
        }
        if (userId == null) {
            USER.remove();
        } else {
            USER.set(userId);
        }
    }
}
