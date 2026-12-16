package com.cma.platform.persistence;

import com.cma.common.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 租户感知数据源：取连接时写入 app.tenant_id */
@ExtendWith(MockitoExtension.class)
class TenantAwareDataSourceTest {

    private static final String TENANT_ID = UUID.randomUUID().toString();

    @Mock
    private DataSource target;
    @Mock
    private Connection connection;
    @Mock
    private PreparedStatement statement;

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    private TenantAwareDataSource dataSource() throws SQLException {
        when(target.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        return new TenantAwareDataSource(target);
    }

    @Test
    void setsTenantFromContext() throws SQLException {
        TenantContext.set(TENANT_ID, UUID.randomUUID().toString());

        Connection result = dataSource().getConnection();

        assertSame(connection, result);
        verify(connection).prepareStatement("select set_config('app.tenant_id', ?, false)");
        verify(statement).setString(1, TENANT_ID);
        verify(statement).execute();
    }

    @Test
    void setsSentinelWithoutContext() throws SQLException {
        dataSource().getConnection();

        verify(statement).setString(1, CmaTenantLineHandler.NO_TENANT);
    }

    @Test
    void appliesTenantToCredentialedConnection() throws SQLException {
        when(target.getConnection("user", "secret")).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        TenantContext.set(TENANT_ID, UUID.randomUUID().toString());

        new TenantAwareDataSource(target).getConnection("user", "secret");

        verify(statement).setString(1, TENANT_ID);
    }
}
