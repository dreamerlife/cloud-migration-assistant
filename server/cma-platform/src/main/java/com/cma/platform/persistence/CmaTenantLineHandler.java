package com.cma.platform.persistence;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.cma.common.TenantContext;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.StringValue;

import java.util.Locale;
import java.util.Set;

/**
 * MyBatis-Plus 租户插件的处理器（T1-02，架构 5.4）：自动为业务表追加 tenant_id 条件。
 * 采取"默认拦截、显式放行"：只有下表中的表不带租户条件，新增业务表默认受保护。
 */
public class CmaTenantLineHandler implements TenantLineHandler {

    /** 无租户上下文时使用的哨兵租户：与任何真实租户都不相等，查询结果为空 */
    public static final String NO_TENANT = "00000000-0000-0000-0000-000000000000";

    private static final String TENANT_COLUMN = "tenant_id";

    /**
     * 不带租户条件的表：
     * tenant 本身；app_user 在登录时尚未建立租户上下文，租户条件由仓储显式追加；
     * invitation 同理（接受邀请发生在登录之前，令牌摘要全库唯一）；
     * account_activation 同理（账号激活发生在登录之前，令牌摘要全库唯一）；
     * node_registration_token 同理（节点注册发生在建立 mTLS 长连接之前，令牌摘要全库唯一）；
     * node_directory 同理（节点握手时按 node_id 跨租户解析 tenant_id，且表本身不启用行级安全）；
     * Flyway 的迁移记录表不属于业务数据。
     */
    private static final Set<String> IGNORED_TABLES = Set.of("tenant", "app_user", "invitation",
            "account_activation", "node_registration_token", "node_directory", "flyway_schema_history");

    @Override
    public Expression getTenantId() {
        String tenantId = TenantContext.tenantId();
        return new StringValue(tenantId == null || tenantId.isBlank() ? NO_TENANT : tenantId);
    }

    @Override
    public String getTenantIdColumn() {
        return TENANT_COLUMN;
    }

    @Override
    public boolean ignoreTable(String tableName) {
        if (tableName == null) {
            return true;
        }
        String normalized = tableName.toLowerCase(Locale.ROOT);
        return IGNORED_TABLES.contains(normalized) || normalized.startsWith("flyway_");
    }
}
