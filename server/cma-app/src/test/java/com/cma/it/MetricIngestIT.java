package com.cma.it;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.Ids;
import com.cma.common.TenantContext;
import com.cma.node.v1.MetricBatch;
import com.cma.node.v1.MetricPoint;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.app.NodeRegistryService;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.perf.domain.MetricNames;
import com.cma.perf.domain.MetricRetentionPolicy;
import com.cma.perf.infra.MetricPartitionMaintainer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T3-12 指标入库集成测试（Testcontainers PostgreSQL）：
 * 200 台 × 6 类指标 COPY 吞吐与幂等 upsert、跨租户/未知主机隔离、
 * 重复序号幂等、归档项目拒绝并回滚账本、日分区自动预建与过期清理。
 */
class MetricIngestIT extends IntegrationTestBase {

    @Autowired
    NodeRegistryService nodeRegistry;

    @Autowired
    MetricPartitionMaintainer partitionMaintainer;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void ingests200HostsBy6MetricsViaCopyUpsertWithIsolationAndLedgerIdempotency() {
        UUID tenantA = Ids.uuidv7();
        UUID tenantB = Ids.uuidv7();
        UUID projectA = Ids.uuidv7();
        UUID projectB = Ids.uuidv7();
        UUID nodeA = Ids.uuidv7();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        jdbc.update("insert into tenant (id, name) values (?, ?), (?, ?)", tenantA, "t-a", tenantB, "t-b");
        TenantContext.runAs(tenantA.toString(), nodeA.toString(), () -> {
            jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date, status) "
                            + "values (?, ?, 'p-a', 'c', array['aliyun'], ?, ?, 'active')",
                    projectA, tenantA, today.minusDays(1), today.plusDays(14));
            jdbc.update("insert into node (id, tenant_id, project_id, mode, name) values (?, ?, ?, 'collect', 'n-a')",
                    nodeA, tenantA, projectA);
            for (int i = 0; i < 200; i++) {
                jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname) values (?, ?, ?, ?::inet, ?)",
                        Ids.uuidv7(), tenantA, projectA, "10.10." + (i / 250) + "." + (i % 250 + 1), "h-" + i);
            }
        });
        TenantContext.runAs(tenantB.toString(), "it", () -> {
            jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date, status) "
                            + "values (?, ?, 'p-b', 'c', array['aliyun'], ?, ?, 'active')",
                    projectB, tenantB, today.minusDays(1), today.plusDays(14));
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname) values (?, ?, ?, '192.168.99.9'::inet, 'other')",
                    Ids.uuidv7(), tenantB, projectB);
        });

        NodeRecord nodeRecord = new NodeRecord(nodeA, tenantA, projectA, "collect", "n-a", "v1", null, null, null, null, 0L, null);
        Instant ts = today.atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(60);
        List<String> sixMetrics = List.of(
                MetricNames.CPU, MetricNames.MEM, MetricNames.DISK_IOPS_R,
                MetricNames.DISK_IOPS_W, MetricNames.NET_RX, MetricNames.NET_TX);

        MetricBatch.Builder batch = MetricBatch.newBuilder();
        for (int i = 0; i < 200; i++) {
            String ip = "10.10." + (i / 250) + "." + (i % 250 + 1);
            for (String m : sixMetrics) {
                batch.addPoints(MetricPoint.newBuilder()
                        .setHostIp(ip).setMetric(m).setTs(ts.getEpochSecond())
                        .setAvg(10.0 + i * 0.1).setMax(20.0 + i * 0.1).build());
            }
        }
        // 未知主机与跨租户主机 IP 不应入库
        batch.addPoints(MetricPoint.newBuilder().setHostIp("10.99.99.99").setMetric(MetricNames.CPU)
                .setTs(ts.getEpochSecond()).setAvg(50).setMax(50).build());
        batch.addPoints(MetricPoint.newBuilder().setHostIp("192.168.99.9").setMetric(MetricNames.CPU)
                .setTs(ts.getEpochSecond()).setAvg(50).setMax(50).build());

        NodeMessage msg = NodeMessage.newBuilder().setSeq(1).setMetricBatch(batch.build()).build();
        long startNs = System.nanoTime();
        Boolean accepted = TenantContext.callAs(tenantA.toString(), nodeA.toString(),
                () -> nodeRegistry.accept(nodeRecord, msg));
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000;
        assertEquals(Boolean.TRUE, accepted);
        assertTrue(elapsedMs < 5000, "200x6 COPY batch took too long: " + elapsedMs + "ms");

        Integer count = jdbc.queryForObject("select count(*) from metric_1m where tenant_id = ?", Integer.class, tenantA);
        assertEquals(1200, count);
        Integer crossTenantCount = jdbc.queryForObject("select count(*) from metric_1m where tenant_id = ?", Integer.class, tenantB);
        assertEquals(0, crossTenantCount);

        // 持续写入：再连续写入 4 个分钟批次（200 台 × 6 指标），验证 COPY 吞吐无积压
        long sustainedStartNs = System.nanoTime();
        for (int minute = 1; minute <= 4; minute++) {
            MetricBatch.Builder next = MetricBatch.newBuilder();
            for (int i = 0; i < 200; i++) {
                String ip = "10.10." + (i / 250) + "." + (i % 250 + 1);
                long minuteTs = ts.plusSeconds(minute * 60L).getEpochSecond();
                for (String m : sixMetrics) {
                    next.addPoints(MetricPoint.newBuilder()
                            .setHostIp(ip).setMetric(m).setTs(minuteTs)
                            .setAvg(10.0 + i * 0.1).setMax(20.0 + i * 0.1).build());
                }
            }
            NodeMessage nextMsg = NodeMessage.newBuilder().setSeq(10 + minute).setMetricBatch(next.build()).build();
            assertEquals(Boolean.TRUE, TenantContext.callAs(tenantA.toString(), nodeA.toString(),
                    () -> nodeRegistry.accept(nodeRecord, nextMsg)));
        }
        long sustainedMs = (System.nanoTime() - sustainedStartNs) / 1_000_000;
        assertTrue(sustainedMs < 5000, "4 sustained 200x6 COPY batches took too long: " + sustainedMs + "ms");
        assertEquals(6000, jdbc.queryForObject("select count(*) from metric_1m where tenant_id = ?", Integer.class, tenantA));

        // 重复 seq 应被账本幂等跳过
        Boolean dup = TenantContext.callAs(tenantA.toString(), nodeA.toString(),
                () -> nodeRegistry.accept(nodeRecord, msg));
        assertEquals(Boolean.FALSE, dup);

        // 补采覆盖同一 (tenant, host, metric, ts) 应幂等 upsert 不增加行数
        NodeMessage upsertMsg = NodeMessage.newBuilder().setSeq(2)
                .setMetricBatch(MetricBatch.newBuilder()
                        .addPoints(MetricPoint.newBuilder().setHostIp("10.10.0.1").setMetric(MetricNames.CPU)
                                .setTs(ts.getEpochSecond()).setAvg(77.5).setMax(88.5).build())
                        .build())
                .build();
        TenantContext.callAs(tenantA.toString(), nodeA.toString(), () -> nodeRegistry.accept(nodeRecord, upsertMsg));
        assertEquals(6000, jdbc.queryForObject("select count(*) from metric_1m where tenant_id = ?", Integer.class, tenantA));
        Double updatedAvg = TenantContext.callAs(tenantA.toString(), nodeA.toString(), () ->
                jdbc.queryForObject(
                        "select avg from metric_1m m join host h on h.id = m.host_id "
                                + "where m.tenant_id = ? and h.ip = '10.10.0.1'::inet and m.metric = 'cpu' and m.ts = ?",
                        Double.class, tenantA, Timestamp.from(ts)));
        assertEquals(77.5, updatedAvg);
    }

    @Test
    void archivedProjectRejectsMetricBatchAndRollsBackLedger() {
        UUID tenant = Ids.uuidv7();
        UUID project = Ids.uuidv7();
        UUID node = Ids.uuidv7();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        jdbc.update("insert into tenant (id, name) values (?, ?)", tenant, "t-arch");
        TenantContext.runAs(tenant.toString(), node.toString(), () -> {
            jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date, status) "
                            + "values (?, ?, 'p-arch', 'c', array['aliyun'], ?, ?, 'archived')",
                    project, tenant, today.minusDays(10), today.minusDays(1));
            jdbc.update("insert into node (id, tenant_id, project_id, mode, name) values (?, ?, ?, 'collect', 'n-arch')",
                    node, tenant, project);
        });

        NodeRecord nodeRecord = new NodeRecord(node, tenant, project, "collect", "n-arch", "v1", null, null, null, null, 0L, null);
        NodeMessage msg = NodeMessage.newBuilder().setSeq(7)
                .setMetricBatch(MetricBatch.newBuilder()
                        .addPoints(MetricPoint.newBuilder().setHostIp("10.0.0.1").setMetric(MetricNames.CPU)
                                .setTs(today.atStartOfDay(ZoneOffset.UTC).toEpochSecond()).setAvg(10).setMax(10).build())
                        .build())
                .build();

        BizException ex = assertThrows(BizException.class, () ->
                TenantContext.callAs(tenant.toString(), node.toString(), () -> nodeRegistry.accept(nodeRecord, msg)));
        assertEquals(ErrorCode.PROJECT_ARCHIVED, ex.errorCode());

        // 账本应已回滚
        Integer ledgerRows = TenantContext.callAs(tenant.toString(), node.toString(), () ->
                jdbc.queryForObject("select count(*) from node_upload where node_id = ? and seq = 7",
                        Integer.class, node));
        assertEquals(0, ledgerRows);
    }

    @Test
    void preCreatesFuturePartitionsAndDropsExpiredWhileKeepingActiveTenantData() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        partitionMaintainer.ensureFuturePartitions(today, 3);
        for (int i = 0; i <= 3; i++) {
            String name = MetricRetentionPolicy.partitionName(today.plusDays(i));
            assertTrue(partitionExists(name), "expected partition " + name);
        }

        LocalDate expiredEmptyDay = today.minusDays(40);
        LocalDate expiredDataDay = today.minusDays(45);
        LocalDate activeOldDataDay = today.minusDays(42);
        partitionMaintainer.ensurePartition(expiredEmptyDay);
        partitionMaintainer.ensurePartition(expiredDataDay);
        partitionMaintainer.ensurePartition(activeOldDataDay);

        UUID tenant = Ids.uuidv7();
        UUID oldProject = Ids.uuidv7();
        UUID oldHost = Ids.uuidv7();
        UUID activeProject = Ids.uuidv7();
        UUID activeHost = Ids.uuidv7();
        jdbc.update("insert into tenant (id, name) values (?, ?)", tenant, "t-ret");
        TenantContext.runAs(tenant.toString(), "it", () -> {
            jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date, status) "
                            + "values (?, ?, 'p-old', 'c', array['aliyun'], ?, ?, 'archived')",
                    oldProject, tenant, today.minusDays(60), today.minusDays(40));
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname) values (?, ?, ?, '10.20.0.1'::inet, 'old-h')",
                    oldHost, tenant, oldProject);
            jdbc.update("insert into project (id, tenant_id, name, customer, clouds, start_date, end_date, status) "
                            + "values (?, ?, 'p-act', 'c', array['aliyun'], ?, ?, 'active')",
                    activeProject, tenant, today.minusDays(50), today.plusDays(10));
            jdbc.update("insert into host (id, tenant_id, project_id, ip, hostname) values (?, ?, ?, '10.20.0.2'::inet, 'act-h')",
                    activeHost, tenant, activeProject);
        });
        jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, 'cpu', ?, 1, 2)",
                tenant, oldHost, Timestamp.from(expiredDataDay.atStartOfDay(ZoneOffset.UTC).toInstant()));
        jdbc.update("insert into metric_1m (tenant_id, host_id, metric, ts, avg, max) values (?, ?, 'cpu', ?, 3, 4)",
                tenant, activeHost, Timestamp.from(activeOldDataDay.atStartOfDay(ZoneOffset.UTC).toInstant()));

        List<String> dropped = partitionMaintainer.dropExpiredPartitions(today, 30);
        assertTrue(dropped.contains(MetricRetentionPolicy.partitionName(expiredEmptyDay)));
        assertTrue(dropped.contains(MetricRetentionPolicy.partitionName(expiredDataDay)));
        assertFalse(dropped.contains(MetricRetentionPolicy.partitionName(activeOldDataDay)));
        assertFalse(partitionExists(MetricRetentionPolicy.partitionName(expiredEmptyDay)));
        assertFalse(partitionExists(MetricRetentionPolicy.partitionName(expiredDataDay)));
        assertTrue(partitionExists(MetricRetentionPolicy.partitionName(activeOldDataDay)));
        assertTrue(partitionExists(MetricRetentionPolicy.partitionName(today)));
    }

    @Test
    void partitionCacheIsNotPoisonedByRolledBackTransaction() {
        LocalDate day = LocalDate.now(ZoneOffset.UTC).plusDays(20);
        String name = MetricRetentionPolicy.partitionName(day);
        assertFalse(partitionExists(name), "test partition should not exist before rollback test");

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        assertThrows(IllegalStateException.class, () -> tx.execute(status -> {
            partitionMaintainer.ensurePartition(day);
            throw new IllegalStateException("rollback");
        }));
        assertFalse(partitionExists(name), "partition DDL should roll back with transaction");

        partitionMaintainer.ensurePartition(day);
        assertTrue(partitionExists(name), "ensurePartition should recreate after rollback");
    }

    private boolean partitionExists(String name) {
        Integer n = jdbc.queryForObject(
                "select count(*) from pg_class c join pg_inherits i on i.inhrelid = c.oid "
                        + "join pg_class p on p.oid = i.inhparent "
                        + "where p.relname = 'metric_1m' and c.relname = ?",
                Integer.class, name);
        return n != null && n == 1;
    }
}
