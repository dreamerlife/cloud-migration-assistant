package com.cma.platform.persistence;

import com.cma.common.TenantContext;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * 租户感知数据源（T1-02，架构 5.4 数据库层）：连接取出时设置会话参数 app.tenant_id，
 * 供业务表的行级安全策略使用。无租户上下文时写入哨兵值，策略比较不成立、查不到任何行。
 */
public class TenantAwareDataSource extends DelegatingDataSource {

    private static final String SET_TENANT = "select set_config('app.tenant_id', ?, false)";

    public TenantAwareDataSource(DataSource targetDataSource) {
        super(targetDataSource);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return applyTenant(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return applyTenant(super.getConnection(username, password));
    }

    private static Connection applyTenant(Connection connection) throws SQLException {
        String tenantId = TenantContext.tenantId();
        try (PreparedStatement statement = connection.prepareStatement(SET_TENANT)) {
            statement.setString(1, tenantId == null || tenantId.isBlank() ? CmaTenantLineHandler.NO_TENANT : tenantId);
            statement.execute();
        }
        return connection;
    }
}
