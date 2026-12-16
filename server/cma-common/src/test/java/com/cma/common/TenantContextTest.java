package com.cma.common;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 租户上下文：读写、清理，以及在指定租户下执行并恢复上下文（任务 #14） */
class TenantContextTest {

    private static final String TENANT = UUID.randomUUID().toString();
    private static final String USER = UUID.randomUUID().toString();

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    @Test
    void setAndClear() {
        TenantContext.set(TENANT, USER);

        assertEquals(TENANT, TenantContext.tenantId());
        assertEquals(USER, TenantContext.userId());

        TenantContext.clear();
        assertNull(TenantContext.tenantId());
        assertNull(TenantContext.userId());
    }

    @Test
    void callAsSetsContextAndRestoresPrevious() {
        TenantContext.set("outer-tenant", "outer-user");

        String result = TenantContext.callAs(TENANT, USER, () -> {
            assertEquals(TENANT, TenantContext.tenantId());
            assertEquals(USER, TenantContext.userId());
            return "done";
        });

        assertEquals("done", result);
        assertEquals("outer-tenant", TenantContext.tenantId(), "嵌套调用结束后恢复外层上下文");
        assertEquals("outer-user", TenantContext.userId());
    }

    @Test
    void callAsClearsWhenThereWasNoPreviousContext() {
        TenantContext.callAs(TENANT, USER, () -> {
            assertEquals(TENANT, TenantContext.tenantId());
            assertEquals(USER, TenantContext.userId());
            return null;
        });

        assertNull(TenantContext.tenantId(), "无外层上下文时结束后必须清理，避免线程复用串租户");
        assertNull(TenantContext.userId());
    }

    @Test
    void callAsRestoresOnException() {
        assertThrows(IllegalStateException.class, () -> TenantContext.callAs(TENANT, USER, () -> {
            throw new IllegalStateException("boom");
        }));

        assertNull(TenantContext.tenantId());
        assertNull(TenantContext.userId());
    }

    @Test
    void runAsSetsContextForRunnable() {
        String[] seen = new String[2];

        TenantContext.runAs(TENANT, USER, () -> {
            seen[0] = TenantContext.tenantId();
            seen[1] = TenantContext.userId();
        });

        assertEquals(TENANT, seen[0]);
        assertEquals(USER, seen[1]);
        assertNull(TenantContext.tenantId());
    }
}
