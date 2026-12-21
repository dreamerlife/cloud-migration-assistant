package com.cma.it;

import com.cma.common.Ids;
import com.cma.common.TenantContext;
import com.cma.perf.app.MetricGapService;
import com.cma.perf.domain.MetricGap;
import com.cma.perf.domain.MetricNames;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T3-14 断点补采集成测试（Testcontainers PostgreSQL）：
 * 50 分钟断网补齐后无缺失；2 小时断网产生精确缺失时段记录；
 * 乱序补报与重复检测幂等；FORCE RLS 多租户隔离。
 */
class MetricGapIT extends IntegrationTestBase {

    @Autowired
    MetricGapService gapService;

    @Autowired
    MetricPartitionMaintainer partitionMaintainer;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void handles50MinRecoveryAnd2HourGapWithIdempotencyAndTenantIsolation() {
        UUID tenantA = Ids.uuidv7();
        UUID tenantB = Ids.uuidv7();
        UUID projectA = Ids.uuidv7();
        UUID hostA = Ids.uuidv7();
        Instant base = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
        partitionMaintainer.ensurePartition(LocalDate.ofInstant(base, ZoneOffset.UTC));

        jdbc.update("insert into tenant (id, name) values (?, ?), (?, ?)", tenantA, "gap-a", tenantB, "gap-b");
        TenantContext.runAs(tenantA.toString(), "it", () -> {
            jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date, status) "
                            + "values (?, ?, 'p-gap', 'c', array['aliyun'], ?, ?, 'active')",
                    projectA, tenantA, LocalDate.ofInstant(base, ZoneOffset.UTC),
                    LocalDate.ofInstant(base, ZoneOffset.UTC).plusDays(14));
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname) values (?, ?, ?, '10.40.0.1'::inet, 'hg')",
                    hostA, tenantA, projectA);
        });

        // 场景 1: 10:00 -> 10:50（断网 50 分钟恢复，且乱序写入） -> 0 缺失
        Instant t1000 = base.plus(Duration.ofHours(10));
        Instant t1050 = t1000.plus(Duration.ofMinutes(50));
        jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, ?, ?, 10, 10)",
                tenantA, hostA, MetricNames.CPU, Timestamp.from(t1050));
        jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, ?, ?, 10, 10)",
                tenantA, hostA, MetricNames.CPU, Timestamp.from(t1000));

        List<MetricGap> noGaps = gapService.detectAndPersistForHost(tenantA, projectA, hostA, t1000, t1050);
        assertTrue(noGaps.isEmpty());
        assertTrue(gapService.findByHost(tenantA, projectA, hostA, t1000, t1050).isEmpty());

        // 场景 2: 再加入 12:50（相对 10:50 中断 2 小时） -> 产生精确 [10:50, 12:50] 缺失段
        Instant t1250 = t1050.plus(Duration.ofHours(2));
        jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, ?, ?, 20, 20)",
                tenantA, hostA, MetricNames.CPU, Timestamp.from(t1250));

        List<MetricGap> detected = gapService.detectAndPersistForHost(tenantA, projectA, hostA, t1000, t1250);
        assertEquals(1, detected.size());
        assertEquals(t1050, detected.get(0).startTs());
        assertEquals(t1250, detected.get(0).endTs());

        // 重复执行幂等
        gapService.detectAndPersistForHost(tenantA, projectA, hostA, t1000, t1250);
        assertEquals(1, gapService.findByHost(tenantA, projectA, hostA, t1000, t1250).size());

        // 租户 B 在 FORCE RLS 下不可见
        assertTrue(gapService.findByHost(tenantB, projectA, hostA, t1000, t1250).isEmpty());

        // 场景 3: 补采 11:50 回填后，两段间隔均 <= 1 小时 -> 原缺失段自动闭合并清除
        Instant t1150 = t1050.plus(Duration.ofHours(1));
        jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, ?, ?, 15, 15)",
                tenantA, hostA, MetricNames.CPU, Timestamp.from(t1150));
        List<MetricGap> afterBackfill = gapService.detectAndPersistForHost(tenantA, projectA, hostA, t1000, t1250);
        assertTrue(afterBackfill.isEmpty());
        assertTrue(gapService.findByHost(tenantA, projectA, hostA, t1000, t1250).isEmpty());
    }
}
