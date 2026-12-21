package com.cma.perf.infra;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JdbcMetricHostLookupTest {

    @Mock
    private JdbcTemplate jdbc;

    @Test
    void returnsEmptyWithoutQueryWhenNoHostIps() {
        JdbcMetricHostLookup lookup = new JdbcMetricHostLookup(jdbc);
        assertTrue(lookup.resolveHostIdsByIp(UUID.randomUUID(), UUID.randomUUID(), List.of()).isEmpty());
        verifyNoInteractions(jdbc);
    }

    @Test
    void resolvesHostIdsWithTenantAndProjectBoundary() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        UUID hostId = UUID.randomUUID();
        Connection connection = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        Array array = mock(Array.class);
        ResultSet rs = mock(ResultSet.class);
        when(connection.createArrayOf(anyString(), any(Object[].class))).thenReturn(array);
        when(rs.getString(1)).thenReturn("10.0.0.1");
        when(rs.getObject(2, UUID.class)).thenReturn(hostId);
        when(connection.prepareStatement(anyString())).thenReturn(ps);

        doAnswer(invocation -> {
            PreparedStatementCreator creator = invocation.getArgument(0);
            RowCallbackHandler handler = invocation.getArgument(1);
            creator.createPreparedStatement(connection);
            verify(ps).setObject(1, tenant);
            verify(ps).setObject(2, project);
            verify(ps).setArray(3, array);
            handler.processRow(rs);
            return null;
        }).when(jdbc).query(any(PreparedStatementCreator.class), any(RowCallbackHandler.class));

        JdbcMetricHostLookup lookup = new JdbcMetricHostLookup(jdbc);
        Map<String, UUID> result = lookup.resolveHostIdsByIp(tenant, project, List.of("10.0.0.1"));

        assertEquals(hostId, result.get("10.0.0.1"));
    }
}
