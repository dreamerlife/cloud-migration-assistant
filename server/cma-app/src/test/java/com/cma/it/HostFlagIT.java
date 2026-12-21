package com.cma.it;

import com.cma.common.Ids;
import com.cma.common.TenantContext;
import com.cma.perf.app.HostFlagService;
import com.cma.perf.domain.MetricNames;
import com.cma.perf.infra.MetricPartitionMaintainer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T3-15 负载标签集成测试（Testcontainers PostgreSQL）：
 * 验证 9 种标签在真实 host.flags / metric_stat / metric_1m / collect_task 数据上的刷新、
 * 非性能状态标签保留、最近一次采集失败判定与幂等重跑。
 */
class HostFlagIT extends IntegrationTestBase {

    @Autowired
    HostFlagService flagService;

    @Autowired
    MetricPartitionMaintainer partitionMaintainer;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void refreshesFlagsAndPreservesExternalStatusFlags() {
        UUID tenant = Ids.uuidv7();
        UUID project = Ids.uuidv7();
        UUID app = Ids.uuidv7();
        UUID idleHost = Ids.uuidv7();
        UUID busyHost = Ids.uuidv7();
        UUID recoveredHost = Ids.uuidv7();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        Instant now = Instant.now();
        Instant start = now.minus(java.time.Duration.ofDays(8));

        jdbc.update("insert into tenant (id, name) values (?, ?)", tenant, "flag-t");
        TenantContext.runAs(tenant.toString(), "it", () -> {
            jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date, status) "
                            + "values (?, ?, 'p-flag', 'c', array['aliyun'], ?, ?, 'active')",
                    project, tenant, today.minusDays(30), today.plusDays(14));
            jdbc.update("insert into application (id, tenant_id, project_id, name) values (?, ?, ?, '核心系统')",
                    app, tenant, project);
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname, os_name, os_version, app_id, flags) "
                            + "values (?, ?, ?, '10.50.0.1'::inet, 'idle-host', 'Ubuntu', '24.04', null, ?::varchar(32)[])",
                    idleHost, tenant, project, "{依赖不完整}");
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname, os_name, os_version, app_id, flags) "
                            + "values (?, ?, ?, '10.50.0.2'::inet, 'busy-host', 'CentOS', '7.9.2009', ?, ?::varchar(32)[])",
                    busyHost, tenant, project, app, "{未采集,清单外}");
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname, os_name, os_version, app_id, flags) "
                            + "values (?, ?, ?, '10.50.0.3'::inet, 'recovered-host', 'Ubuntu', '24.04', ?, ?::varchar(32)[])",
                    recoveredHost, tenant, project, app, "{采集失败}");
        });

        // 空闲主机：8 天跨度 + CPU P95 4.9 / MEM P95 19.9
        jdbc.update("insert into metric_stat (host_id, tenant_id, metric, window_days, avg, p95, peak) "
                + "values (?, ?, 'cpu', 14, 4.0, 4.9, 5.0), (?, ?, 'mem', 14, 18.0, 19.9, 20.0), "
                + "(?, ?, 'disk_used', 14, 20.0, 20.0, 21.0)",
                idleHost, tenant, idleHost, tenant, idleHost, tenant);
        partitionMaintainer.ensurePartition(LocalDate.ofInstant(start, ZoneOffset.UTC));
        partitionMaintainer.ensurePartition(today);
        jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, ?, ?, 1, 1), "
                        + "(?, ?, ?, ?, 1, 1)",
                tenant, idleHost, MetricNames.CPU, Timestamp.from(start),
                tenant, idleHost, MetricNames.CPU, Timestamp.from(now));

        // 高负载 + 磁盘瓶颈 + 停止维护主机：最近一次采集任务失败
        jdbc.update("insert into metric_stat (host_id, tenant_id, metric, window_days, avg, p95, peak) "
                + "values (?, ?, 'cpu', 14, 85.0, 85.0, 90.0), (?, ?, 'mem', 14, 40.0, 40.0, 41.0), "
                + "(?, ?, 'disk_used', 14, 82.0, 82.0, 83.0)",
                busyHost, tenant, busyHost, tenant, busyHost, tenant);
        jdbc.update("insert into collect_task (id, tenant_id, project_id, name, method, targets, options, status, "
                        + "percent, failures, created_by, created_at, updated_at) "
                        + "values (?, ?, ?, '采集', 'ssh', '[\"10.50.0.2\"]'::jsonb, '{}'::jsonb, 'completed', 100, "
                        + "'[{\"target\":\"10.50.0.2\",\"reason\":\"permission_denied\",\"detail\":\"x\"}]'::jsonb, ?, ?, ?)",
                Ids.uuidv7(), tenant, project, Ids.uuidv7(), Timestamp.from(now), Timestamp.from(now));

        // 恢复主机：较早任务失败、最近任务成功 -> 清除 采集失败
        jdbc.update("insert into collect_task (id, tenant_id, project_id, name, method, targets, options, status, "
                        + "percent, failures, created_by, created_at, updated_at) "
                        + "values (?, ?, ?, '旧采集', 'ssh', '[\"10.50.0.3\"]'::jsonb, '{}'::jsonb, 'failed', 100, "
                        + "'[{\"target\":\"10.50.0.3\",\"reason\":\"connect_timeout\",\"detail\":\"x\"}]'::jsonb, ?, ?, ?)",
                Ids.uuidv7(), tenant, project, Ids.uuidv7(),
                Timestamp.from(now.minusSeconds(3600)), Timestamp.from(now.minusSeconds(3600)));
        jdbc.update("insert into collect_task (id, tenant_id, project_id, name, method, targets, options, status, "
                        + "percent, failures, created_by, created_at, updated_at) "
                        + "values (?, ?, ?, '新采集', 'ssh', '[\"10.50.0.3\"]'::jsonb, '{}'::jsonb, 'completed', 100, "
                        + "'[]'::jsonb, ?, ?, ?)",
                Ids.uuidv7(), tenant, project, Ids.uuidv7(), Timestamp.from(now), Timestamp.from(now));

        assertEquals(3, flagService.refreshProjectFlags(tenant, project));

        List<String> idleFlags = flagsOf(idleHost);
        assertTrue(idleFlags.containsAll(List.of("闲置", "未归属应用", "依赖不完整")));
        assertEquals(List.of("闲置", "未归属应用", "依赖不完整"), idleFlags);

        List<String> busyFlags = flagsOf(busyHost);
        assertEquals(List.of("高负载", "磁盘瓶颈", "系统停止维护", "未采集", "清单外", "采集失败"), busyFlags);

        assertTrue(flagsOf(recoveredHost).isEmpty());

        // 幂等重跑不再更新
        assertEquals(0, flagService.refreshProjectFlags(tenant, project));
    }

    private List<String> flagsOf(UUID hostId) {
        return jdbc.query("select flags from host where id = ?", (rs, rowNum) -> {
            var arr = rs.getArray(1);
            if (arr == null) {
                return List.<String>of();
            }
            return Arrays.asList((String[]) arr.getArray());
        }, hostId).stream().findFirst().orElse(List.of());
    }
}
