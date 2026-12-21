package com.cma.perf.app;

import com.cma.perf.domain.MetricStat;
import com.cma.perf.domain.MetricStatRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MetricStatServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();

    @Mock
    private MetricStatRepository stats;
    @Mock
    private JdbcTemplate jdbc;

    @Test
    void recomputesAndQueriesWithNormalizedWindowAndTenantContext() {
        MetricStat stat = new MetricStat(TENANT, HOST, "cpu", 14, 10.0, 20.0, 30.0);
        when(stats.recomputeForProject(TENANT, PROJECT, 14, NOW)).thenReturn(2);
        when(stats.recomputeForHost(TENANT, HOST, 30, NOW)).thenReturn(1);
        when(stats.findByHost(TENANT, HOST)).thenReturn(List.of(stat));
        when(stats.findByProject(TENANT, PROJECT)).thenReturn(Map.of(HOST, List.of(stat)));
        MetricStatService service = new MetricStatService(stats, jdbc, CLOCK);

        assertEquals(2, service.recomputeProject(TENANT, PROJECT, 0));
        assertEquals(1, service.recomputeHost(TENANT, HOST, 30));
        assertEquals(List.of(stat), service.findByHost(TENANT, HOST));
        assertEquals(Map.of(HOST, List.of(stat)), service.findByProject(TENANT, PROJECT));
        assertThrows(IllegalArgumentException.class, () -> service.recomputeProject(TENANT, PROJECT, 10));
    }

    @Test
    void scheduledRecomputeIteratesTenantsAndActiveProjects() {
        UUID tenantB = UUID.randomUUID();
        UUID projectB = UUID.randomUUID();
        when(jdbc.queryForList("select id from tenant", UUID.class)).thenReturn(List.of(TENANT, tenantB));
        when(jdbc.queryForList(contains("from project where tenant_id = ? and status = 'active'"),
                eq(UUID.class), eq(TENANT))).thenReturn(List.of(PROJECT));
        when(jdbc.queryForList(contains("from project where tenant_id = ? and status = 'active'"),
                eq(UUID.class), eq(tenantB))).thenReturn(List.of(projectB));
        when(stats.recomputeForProject(TENANT, PROJECT, 14, NOW)).thenReturn(2);
        when(stats.recomputeForProject(tenantB, projectB, 14, NOW)).thenReturn(1);
        MetricStatService service = new MetricStatService(stats, jdbc, CLOCK);

        service.scheduledRecompute();

        verify(stats).recomputeForProject(TENANT, PROJECT, 14, NOW);
        verify(stats).recomputeForProject(tenantB, projectB, 14, NOW);
    }
}
