package com.cma.it;

import com.cma.common.Ids;
import com.cma.common.TenantContext;
import com.cma.perf.app.MetricStatService;
import com.cma.perf.domain.MetricNames;
import com.cma.perf.domain.MetricStat;
import com.cma.perf.domain.MetricStatCalculator;
import com.cma.perf.infra.MetricPartitionMaintainer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T3-13 统计值集成测试（Testcontainers PostgreSQL）：
 * 验证 avg / P95（percentile_cont(0.95)）/ peak 与离线基准完全一致、
 * 7/14/30 天窗口边界与覆盖更新、空数据、单点、多租户 FORCE RLS 隔离及定时任务。
 */
class MetricStatIT extends IntegrationTestBase {

    @Autowired
    MetricStatService statService;

    @Autowired
    MetricPartitionMaintainer partitionMaintainer;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void computesExactAvgP95PeakAcross7_14_30DayWindowsAndIsolatesTenants() {
        UUID tenantA = Ids.uuidv7();
        UUID tenantB = Ids.uuidv7();
        UUID projectA = Ids.uuidv7();
        UUID projectB = Ids.uuidv7();
        UUID hostA = Ids.uuidv7();
        UUID hostB = Ids.uuidv7();
        UUID emptyHost = Ids.uuidv7();

        Instant now = Instant.now();
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);

        jdbc.update("insert into tenant (id, name) values (?, ?), (?, ?)", tenantA, "stat-a", tenantB, "stat-b");
        TenantContext.runAs(tenantA.toString(), "it", () -> {
            jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date, status) "
                            + "values (?, ?, 'p-a', 'c', array['aliyun'], ?, ?, 'active')",
                    projectA, tenantA, today.minusDays(35), today.plusDays(14));
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname) values (?, ?, ?, '10.30.0.1'::inet, 'ha')",
                    hostA, tenantA, projectA);
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname) values (?, ?, ?, '10.30.0.2'::inet, 'empty')",
                    emptyHost, tenantA, projectA);
        });
        TenantContext.runAs(tenantB.toString(), "it", () -> {
            jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date, status) "
                            + "values (?, ?, 'p-b', 'c', array['aliyun'], ?, ?, 'active')",
                    projectB, tenantB, today.minusDays(35), today.plusDays(14));
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname) values (?, ?, ?, '10.30.0.1'::inet, 'hb')",
                    hostB, tenantB, projectB);
        });

        Instant recent = now.minus(Duration.ofDays(3));
        Instant day10 = now.minus(Duration.ofDays(10));
        Instant day20 = now.minus(Duration.ofDays(20));
        partitionMaintainer.ensurePartition(LocalDate.ofInstant(recent, ZoneOffset.UTC));
        partitionMaintainer.ensurePartition(LocalDate.ofInstant(day10, ZoneOffset.UTC));
        partitionMaintainer.ensurePartition(LocalDate.ofInstant(day20, ZoneOffset.UTC));

        double[] recentVals = new double[20];
        for (int i = 0; i < 20; i++) {
            double v = (i + 1) * 5.0;
            recentVals[i] = v;
            jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, ?, ?, ?, ?)",
                    tenantA, hostA, MetricNames.CPU, Timestamp.from(recent.minusSeconds(i * 60L)), v, v + 5.0);
        }
        jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, ?, ?, ?, ?)",
                tenantA, hostA, MetricNames.CPU, Timestamp.from(day10), 10.0, 15.0);
        jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, ?, ?, ?, ?)",
                tenantA, hostA, MetricNames.CPU, Timestamp.from(day20), 90.0, 99.0);

        jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, ?, ?, ?, ?)",
                tenantB, hostB, MetricNames.MEM, Timestamp.from(recent), 55.0, 60.0);

        // 7d window
        statService.recomputeProject(tenantA, projectA, 7);
        List<MetricStat> s7 = statService.findByHost(tenantA, hostA);
        assertEquals(1, s7.size());
        assertEquals(7, s7.get(0).windowDays());
        assertEquals(MetricStatCalculator.average(recentVals), s7.get(0).avg(), 1e-9);
        assertEquals(MetricStatCalculator.percentileCont(recentVals, 0.95), s7.get(0).p95(), 1e-9);
        assertEquals(105.0, s7.get(0).peak(), 1e-9);
        assertTrue(statService.findByHost(tenantA, emptyHost).isEmpty());

        // 14d window
        double[] vals14 = new double[21];
        System.arraycopy(recentVals, 0, vals14, 0, 20);
        vals14[20] = 10.0;
        statService.recomputeProject(tenantA, projectA, 14);
        MetricStat s14 = statService.findByHost(tenantA, hostA).get(0);
        assertEquals(14, s14.windowDays());
        assertEquals(MetricStatCalculator.average(vals14), s14.avg(), 1e-9);
        assertEquals(MetricStatCalculator.percentileCont(vals14, 0.95), s14.p95(), 1e-9);
        assertEquals(105.0, s14.peak(), 1e-9);

        // 30d window
        double[] vals30 = new double[22];
        System.arraycopy(vals14, 0, vals30, 0, 21);
        vals30[21] = 90.0;
        statService.recomputeHost(tenantA, hostA, 30);
        MetricStat s30 = statService.findByHost(tenantA, hostA).get(0);
        assertEquals(30, s30.windowDays());
        assertEquals(MetricStatCalculator.average(vals30), s30.avg(), 1e-9);
        assertEquals(MetricStatCalculator.percentileCont(vals30, 0.95), s30.p95(), 1e-9);
        assertEquals(105.0, s30.peak(), 1e-9);

        // tenant B single point + scheduler + isolation
        statService.recomputeAllActiveProjects();
        MetricStat sb = statService.findByHost(tenantB, hostB).get(0);
        assertEquals(55.0, sb.avg(), 1e-9);
        assertEquals(55.0, sb.p95(), 1e-9);
        assertEquals(60.0, sb.peak(), 1e-9);

        assertTrue(statService.findByHost(tenantA, hostB).isEmpty());
        Map<UUID, List<MetricStat>> projAStats = statService.findByProject(tenantA, projectA);
        assertEquals(1, projAStats.size());
        assertTrue(projAStats.containsKey(hostA));
    }
}
