package com.cma.platform.persistence;

import com.cma.common.TenantContext;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.StringValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 租户插件处理器：默认拦截、显式放行，无上下文时用哨兵租户 */
class CmaTenantLineHandlerTest {

    private final CmaTenantLineHandler handler = new CmaTenantLineHandler();

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void ignoresTablesWithoutTenantCondition() {
        assertTrue(handler.ignoreTable("tenant"));
        assertTrue(handler.ignoreTable("app_user"));
        assertTrue(handler.ignoreTable("APP_USER"), "表名大小写不敏感");
        assertTrue(handler.ignoreTable("invitation"), "接受邀请时尚无租户上下文");
        assertTrue(handler.ignoreTable("node_registration_token"), "节点注册时尚无租户上下文");
        assertTrue(handler.ignoreTable("node_directory"), "节点握手时按 node_id 跨租户解析租户");
        assertTrue(handler.ignoreTable("flyway_schema_history"));
        assertTrue(handler.ignoreTable("flyway_anything"));
        assertTrue(handler.ignoreTable(null));
    }

    @Test
    void interceptsBusinessTables() {
        assertFalse(handler.ignoreTable("project"));
        assertFalse(handler.ignoreTable("member"));
        assertFalse(handler.ignoreTable("host"));
        assertFalse(handler.ignoreTable("audit_log"));
        assertFalse(handler.ignoreTable("new_table_added_later"), "新增业务表默认受保护");
    }

    @Test
    void tenantColumnIsTenantId() {
        assertEquals("tenant_id", handler.getTenantIdColumn());
    }

    @Test
    void tenantIdFromContext() {
        String tenantId = UUID.randomUUID().toString();
        TenantContext.set(tenantId, UUID.randomUUID().toString());

        Expression expression = handler.getTenantId();

        assertTrue(expression instanceof StringValue);
        assertEquals(tenantId, ((StringValue) expression).getValue());
    }

    @Test
    void sentinelTenantWhenContextMissing() {
        assertEquals(CmaTenantLineHandler.NO_TENANT, value(handler.getTenantId()));

        TenantContext.set("  ", UUID.randomUUID().toString());
        assertEquals(CmaTenantLineHandler.NO_TENANT, value(handler.getTenantId()));
    }

    private static String value(Expression expression) {
        return ((StringValue) expression).getValue();
    }
}
