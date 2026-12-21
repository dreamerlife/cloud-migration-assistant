package com.cma.perf.infra;

import com.cma.perf.domain.MetricSeriesPoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JdbcHostMetricsRepositoryTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final Instant FROM = Instant.parse("2026-12-07T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-21T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;

    @Test
    void checksHostWithinTenantAndProject() {
        when(jdbc.queryForObject(contains("from host where tenant_id = ? and project_id = ? and id = ?"),
                eq(Boolean.class), eq(TENANT), eq(PROJECT), eq(HOST))).thenReturn(true);
        JdbcHostMetricsRepository repository = new JdbcHostMetricsRepository(jdbc);
        assertTrue(repository.hostExists(TENANT, PROJECT, HOST));

        when(jdbc.queryForObject(contains("from host where tenant_id = ? and project_id = ? and id = ?"),
                eq(Boolean.class), eq(TENANT), eq(PROJECT), eq(HOST))).thenReturn(false);
        assertFalse(repository.hostExists(TENANT, PROJECT, HOST));
    }

    @Test
    void returnsEmptyWithoutQueryWhenNoMetrics() {
        JdbcHostMetricsRepository repository = new JdbcHostMetricsRepository(jdbc);
        assertTrue(repository.findSeries(TENANT, HOST, List.of(), FROM, TO).isEmpty());
        verifyNoInteractions(jdbc);
    }

    @Test
    void queriesSeriesOrderedAndGroupsByMetric() throws Exception {
        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            ResultSet rs1 = mock(ResultSet.class);
            when(rs1.getString("metric")).thenReturn("cpu");
            when(rs1.getTimestamp("ts")).thenReturn(Timestamp.from(FROM));
            when(rs1.getDouble("avg")).thenReturn(10.0);
            when(rs1.getDouble("max")).thenReturn(20.0);
            ResultSet rs2 = mock(ResultSet.class);
            when(rs2.getString("metric")).thenReturn("cpu");
            when(rs2.getTimestamp("ts")).thenReturn(Timestamp.from(FROM.plusSeconds(60)));
            when(rs2.getDouble("avg")).thenReturn(30.0);
            when(rs2.getDouble("max")).thenReturn(40.0);
            handler.processRow(rs1);
            handler.processRow(rs2);
            return null;
        }).when(jdbc).query(contains("from metric_1m"), any(RowCallbackHandler.class),
                any(Object[].class));

        JdbcHostMetricsRepository repository = new JdbcHostMetricsRepository(jdbc);
        Map<String, List<MetricSeriesPoint>> result = repository.findSeries(
                TENANT, HOST, List.of("cpu", "mem"), FROM, TO);

        assertEquals(1, result.size());
        assertEquals(List.of(
                new MetricSeriesPoint(FROM, 10.0, 20.0),
                new MetricSeriesPoint(FROM.plusSeconds(60), 30.0, 40.0)), result.get("cpu"));
    }
}
