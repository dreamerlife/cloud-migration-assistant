package com.cma.perf.app;

import com.cma.common.TenantContext;
import com.cma.perf.domain.MetricNames;
import com.cma.perf.domain.MetricStat;
import com.cma.perf.domain.MetricStatRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HostFlagServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();

    @Mock
    private MetricStatRepository metricStats;
    @Mock
    private JdbcTemplate jdbc;

    @Test
    void refreshProjectFlagsEvaluatesAndUpdatesChangedHost() throws Exception {
        when(metricStats.findByProject(TENANT, PROJECT)).thenReturn(Map.of(HOST, List.of(
                new MetricStat(TENANT, HOST, MetricNames.CPU, 14, 4.0, 4.0, 4.0),
                new MetricStat(TENANT, HOST, MetricNames.MEM, 14, 10.0, 10.0, 10.0),
                new MetricStat(TENANT, HOST, MetricNames.DISK_USED, 14, 30.0, 30.0, 30.0))));

        doAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            Array flagsArray = mock(Array.class);
            when(rs.getObject(1, UUID.class)).thenReturn(HOST);
            when(rs.getString(2)).thenReturn("CentOS");
            when(rs.getString(3)).thenReturn("7");
            when(rs.getObject(4, UUID.class)).thenReturn(null);
            when(rs.getArray(5)).thenReturn(flagsArray);
            when(flagsArray.getArray()).thenReturn(new String[]{"依赖不完整", "闲置", "采集失败"});
            return List.of(mapper.mapRow(rs, 0));
        }).when(jdbc).query(contains("select id, os_name, os_version, app_id, flags from host"),
                any(RowMapper.class), eq(TENANT), eq(PROJECT));

        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getObject(1, UUID.class)).thenReturn(HOST);
            when(rs.getTimestamp(2)).thenReturn(Timestamp.from(NOW.minus(Duration.ofDays(8))));
            when(rs.getTimestamp(3)).thenReturn(Timestamp.from(NOW));
            handler.processRow(rs);
            return null;
        }).when(jdbc).query(contains("select m.host_id, min(m.ts), max(m.ts)"),
                any(RowCallbackHandler.class), eq(TENANT), eq(PROJECT));

        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getObject(1, UUID.class)).thenReturn(HOST);
            when(rs.getBoolean(2)).thenReturn(false);
            handler.processRow(rs);
            return null;
        }).when(jdbc).query(contains("with host_targets"), any(RowCallbackHandler.class),
                eq(TENANT), eq(PROJECT));

        when(jdbc.update(any(PreparedStatementCreator.class))).thenReturn(1);

        HostFlagService service = new HostFlagService(metricStats, jdbc, CLOCK);
        assertEquals(1, service.refreshProjectFlags(TENANT, PROJECT));
        assertNull(TenantContext.tenantId());

        ArgumentCaptor<PreparedStatementCreator> creatorCaptor = ArgumentCaptor.forClass(PreparedStatementCreator.class);
        verify(jdbc).update(creatorCaptor.capture());
        Connection connection = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        Array createdArray = mock(Array.class);
        when(connection.prepareStatement(contains("update host set flags"))).thenReturn(ps);
        when(connection.createArrayOf(eq("text"), any(Object[].class))).thenReturn(createdArray);
        creatorCaptor.getValue().createPreparedStatement(connection);

        verify(ps).setArray(1, createdArray);
        verify(ps).setObject(2, TENANT);
        verify(ps).setObject(3, HOST);
        ArgumentCaptor<Object[]> arrayCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(connection).createArrayOf(eq("text"), arrayCaptor.capture());
        assertArrayEquals(new Object[]{"闲置", "系统停止维护", "未归属应用", "依赖不完整"}, arrayCaptor.getValue());
    }

    @Test
    void refreshProjectFlagsUsesDefault14DayWindowOnly() throws Exception {
        // metric_stat 同时存在 30 天与 14 天窗口：标签必须取 14 天 P95，不能被 30 天高值误判。
        when(metricStats.findByProject(TENANT, PROJECT)).thenReturn(Map.of(HOST, List.of(
                new MetricStat(TENANT, HOST, MetricNames.CPU, 30, 50.0, 96.0, 96.0),
                new MetricStat(TENANT, HOST, MetricNames.CPU, 14, 4.0, 4.0, 4.0),
                new MetricStat(TENANT, HOST, MetricNames.MEM, 30, 60.0, 90.0, 90.0),
                new MetricStat(TENANT, HOST, MetricNames.MEM, 14, 10.0, 10.0, 10.0),
                new MetricStat(TENANT, HOST, MetricNames.DISK_USED, 30, 90.0, 90.0, 90.0),
                new MetricStat(TENANT, HOST, MetricNames.DISK_USED, 14, 30.0, 30.0, 30.0))));

        doAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            Array flagsArray = mock(Array.class);
            when(rs.getObject(1, UUID.class)).thenReturn(HOST);
            when(rs.getString(2)).thenReturn("Ubuntu");
            when(rs.getString(3)).thenReturn("24.04");
            when(rs.getObject(4, UUID.class)).thenReturn(null);
            when(rs.getArray(5)).thenReturn(flagsArray);
            when(flagsArray.getArray()).thenReturn(new String[0]);
            return List.of(mapper.mapRow(rs, 0));
        }).when(jdbc).query(contains("select id, os_name, os_version, app_id, flags from host"),
                any(RowMapper.class), eq(TENANT), eq(PROJECT));
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getObject(1, UUID.class)).thenReturn(HOST);
            when(rs.getTimestamp(2)).thenReturn(Timestamp.from(NOW.minus(Duration.ofDays(8))));
            when(rs.getTimestamp(3)).thenReturn(Timestamp.from(NOW));
            handler.processRow(rs);
            return null;
        }).when(jdbc).query(contains("select m.host_id, min(m.ts), max(m.ts)"),
                any(RowCallbackHandler.class), eq(TENANT), eq(PROJECT));
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getObject(1, UUID.class)).thenReturn(HOST);
            when(rs.getBoolean(2)).thenReturn(false);
            handler.processRow(rs);
            return null;
        }).when(jdbc).query(contains("with host_targets"), any(RowCallbackHandler.class),
                eq(TENANT), eq(PROJECT));
        when(jdbc.update(any(PreparedStatementCreator.class))).thenReturn(1);

        HostFlagService service = new HostFlagService(metricStats, jdbc, CLOCK);
        service.refreshProjectFlags(TENANT, PROJECT);

        ArgumentCaptor<PreparedStatementCreator> creatorCaptor = ArgumentCaptor.forClass(PreparedStatementCreator.class);
        verify(jdbc).update(creatorCaptor.capture());
        Connection connection = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        Array createdArray = mock(Array.class);
        when(connection.prepareStatement(contains("update host set flags"))).thenReturn(ps);
        when(connection.createArrayOf(eq("text"), any(Object[].class))).thenReturn(createdArray);
        creatorCaptor.getValue().createPreparedStatement(connection);
        ArgumentCaptor<Object[]> arrayCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(connection).createArrayOf(eq("text"), arrayCaptor.capture());
        java.util.List<Object> flags = java.util.List.of(arrayCaptor.getValue());
        // 14 天窗口下为闲置而非高负载，也没有 30 天窗口导致的磁盘瓶颈。
        assertTrue(flags.contains("闲置"));
        assertFalse(flags.contains("高负载"));
        assertFalse(flags.contains("磁盘瓶颈"));
    }

    @Test
    void refreshProjectFlagsSkipsUpdateWhenFlagsUnchanged() throws Exception {
        when(metricStats.findByProject(TENANT, PROJECT)).thenReturn(Map.of());
        doAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.getObject(1, UUID.class)).thenReturn(HOST);
            when(rs.getString(2)).thenReturn("Ubuntu");
            when(rs.getString(3)).thenReturn("24.04");
            when(rs.getObject(4, UUID.class)).thenReturn(UUID.randomUUID());
            when(rs.getArray(5)).thenReturn(null);
            return List.of(mapper.mapRow(rs, 0));
        }).when(jdbc).query(contains("select id, os_name, os_version, app_id, flags from host"),
                any(RowMapper.class), eq(TENANT), eq(PROJECT));
        doAnswer(invocation -> null).when(jdbc).query(contains("select m.host_id, min(m.ts), max(m.ts)"),
                any(RowCallbackHandler.class), eq(TENANT), eq(PROJECT));
        doAnswer(invocation -> null).when(jdbc).query(contains("with host_targets"),
                any(RowCallbackHandler.class), eq(TENANT), eq(PROJECT));

        HostFlagService service = new HostFlagService(metricStats, jdbc, CLOCK);
        assertEquals(0, service.refreshProjectFlags(TENANT, PROJECT));
        verify(jdbc, never()).update(any(PreparedStatementCreator.class));
    }

    @Test
    void refreshAllActiveProjectsIteratesTenantsAndProjects() {
        UUID tenantB = UUID.randomUUID();
        UUID projectB = UUID.randomUUID();
        when(jdbc.queryForList("select id from tenant", UUID.class)).thenReturn(List.of(TENANT, tenantB));
        when(jdbc.queryForList(contains("from project where tenant_id = ? and status = 'active'"),
                eq(UUID.class), eq(TENANT))).thenReturn(List.of(PROJECT));
        when(jdbc.queryForList(contains("from project where tenant_id = ? and status = 'active'"),
                eq(UUID.class), eq(tenantB))).thenReturn(List.of(projectB));

        HostFlagService service = spy(new HostFlagService(metricStats, jdbc, CLOCK));
        doReturn(1).when(service).refreshProjectFlags(TENANT, PROJECT);
        doReturn(2).when(service).refreshProjectFlags(tenantB, projectB);

        assertEquals(3, service.refreshAllActiveProjects());
        verify(service).refreshProjectFlags(TENANT, PROJECT);
        verify(service).refreshProjectFlags(tenantB, projectB);
        service.scheduledRefresh();
        verify(service, org.mockito.Mockito.times(2)).refreshProjectFlags(TENANT, PROJECT);
        verify(service, org.mockito.Mockito.times(2)).refreshProjectFlags(tenantB, projectB);
    }
}
