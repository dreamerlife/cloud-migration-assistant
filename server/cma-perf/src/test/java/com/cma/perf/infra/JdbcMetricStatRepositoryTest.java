package com.cma.perf.infra;

import com.cma.perf.domain.MetricStat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JdbcMetricStatRepositoryTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;

    @Test
    void recomputesProjectAndHostWithWindowBounds() {
        when(jdbc.update(contains("and h.project_id = ?"), any(), any(), any(), any(), any())).thenReturn(3);
        when(jdbc.update(contains("and m.host_id = ?"), any(), any(), any(), any(), any())).thenReturn(2);
        JdbcMetricStatRepository repository = new JdbcMetricStatRepository(jdbc);

        assertEquals(3, repository.recomputeForProject(TENANT, PROJECT, 14, NOW));
        verify(jdbc).update(contains("and h.project_id = ?"),
                eq(14), eq(TENANT), eq(PROJECT),
                eq(Timestamp.from(NOW.minusSeconds(14 * 86400L))), eq(Timestamp.from(NOW)));

        assertEquals(2, repository.recomputeForHost(TENANT, HOST, 30, NOW));
        verify(jdbc).update(contains("and m.host_id = ?"),
                eq(30), eq(TENANT), eq(HOST),
                eq(Timestamp.from(NOW.minusSeconds(30 * 86400L))), eq(Timestamp.from(NOW)));
    }

    @Test
    void mapsHostAndProjectQueries() throws Exception {
        JdbcMetricStatRepository repository = new JdbcMetricStatRepository(jdbc);
        MetricStat expected = new MetricStat(TENANT, HOST, "cpu", 14, 10.0, 20.0, 30.0);

        when(jdbc.query(contains("from metric_stat"), any(RowMapper.class), eq(TENANT), eq(HOST)))
                .thenAnswer(invocation -> {
                    RowMapper<MetricStat> mapper = invocation.getArgument(1);
                    return List.of(mapper.mapRow(resultSet(TENANT, HOST, "cpu", 14, 10.0, 20.0, 30.0), 0));
                });
        assertEquals(List.of(expected), repository.findByHost(TENANT, HOST));

        doAnswer(invocation -> {
            RowCallbackHandler handler = invocation.getArgument(1);
            handler.processRow(resultSet(TENANT, HOST, "cpu", 14, 10.0, 20.0, 30.0));
            handler.processRow(resultSet(TENANT, HOST, "mem", 14, 40.0, 50.0, 60.0));
            return null;
        }).when(jdbc).query(contains("from metric_stat s"), any(RowCallbackHandler.class),
                eq(TENANT), eq(PROJECT));

        Map<UUID, List<MetricStat>> byProject = repository.findByProject(TENANT, PROJECT);
        assertEquals(1, byProject.size());
        assertEquals(2, byProject.get(HOST).size());
        assertEquals("cpu", byProject.get(HOST).get(0).metric());
        assertEquals("mem", byProject.get(HOST).get(1).metric());
    }

    private static ResultSet resultSet(UUID tenant, UUID host, String metric, int windowDays,
                                       double avg, double p95, double peak) throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject(1, UUID.class)).thenReturn(tenant);
        when(rs.getObject(2, UUID.class)).thenReturn(host);
        when(rs.getString(3)).thenReturn(metric);
        when(rs.getInt(4)).thenReturn(windowDays);
        when(rs.getDouble(5)).thenReturn(avg);
        when(rs.getDouble(6)).thenReturn(p95);
        when(rs.getDouble(7)).thenReturn(peak);
        return rs;
    }
}
