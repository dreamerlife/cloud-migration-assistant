package com.cma.perf.infra;

import com.cma.common.TenantContext;
import com.cma.perf.domain.MetricRetentionPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * metric_1m 按天分区自动维护（T3-12，参考 AuditPartitionMaintainer）：
 * 启动与每日 02:15 预建今天及未来 3 天 UTC 分区，并清理过期分区。
 * 因表与分区均由 cma_app 属主执行创建，分区属主保持一致。
 */
@Component
public class MetricPartitionMaintainer {

    private static final Logger log = LoggerFactory.getLogger(MetricPartitionMaintainer.class);

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Set<LocalDate> knownPartitions = ConcurrentHashMap.newKeySet();

    public MetricPartitionMaintainer(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        try {
            maintain();
        } catch (RuntimeException e) {
            log.warn("metric_1m partition maintenance on startup failed: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 15 2 * * *")
    public void maintain() {
        LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        ensureFuturePartitions(today, MetricRetentionPolicy.DEFAULT_PRE_CREATE_DAYS);
        dropExpiredPartitions(today, MetricRetentionPolicy.DEFAULT_RETENTION_AFTER_END_DAYS);
    }

    /** 预建 [today, today + preCreateDays] UTC 日分区 */
    public void ensureFuturePartitions(LocalDate todayUtc, int preCreateDays) {
        for (LocalDate day : MetricRetentionPolicy.datesToEnsure(todayUtc, preCreateDays)) {
            ensurePartition(day);
        }
    }

    /** 幂等创建指定 UTC 日期的分区 */
    public void ensurePartition(LocalDate utcDate) {
        if (knownPartitions.contains(utcDate)) {
            return;
        }
        String name = MetricRetentionPolicy.partitionName(utcDate);
        String from = utcDate + " 00:00:00+00";
        String to = utcDate.plusDays(1) + " 00:00:00+00";
        jdbc.execute("create table if not exists " + name + " partition of metric_1m for values from ('"
                + from + "') to ('" + to + "')");
        // 事务内创建时等提交成功后再记入缓存，避免后续语句回滚导致分区不存在但缓存仍命中。
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    knownPartitions.add(utcDate);
                }
            });
        } else {
            knownPartitions.add(utcDate);
        }
    }

    /**
     * 清理过期日分区（口径见 docs/database/schema.md）：
     * 1) 当天与未来分区永不删除；
     * 2) 分区非空时：若已不存在任何属于「project.end_date + retentionDays >= todayUtc」的指标行则删除；
     * 3) 分区为空时：若分区上界 <= todayUtc - retentionDays 则删除。
     *
     * @return 被删除的分区名列表
     */
    public List<String> dropExpiredPartitions(LocalDate todayUtc, int retentionAfterEndDays) {
        List<String> partitions = jdbc.queryForList("""
                select c.relname
                from pg_class c
                join pg_inherits i on i.inhrelid = c.oid
                join pg_class p on p.oid = i.inhparent
                where p.relname = 'metric_1m' and c.relname ~ '^metric_1m_[0-9]{8}$'
                order by c.relname
                """, String.class);
        LocalDate minProjectEndDate = todayUtc.minusDays(Math.max(0, retentionAfterEndDays));
        List<String> dropped = new java.util.ArrayList<>();
        for (String partition : partitions) {
            Optional<LocalDate> parsed = MetricRetentionPolicy.parsePartitionDate(partition);
            if (parsed.isEmpty()) {
                continue;
            }
            LocalDate day = parsed.get();
            if (MetricRetentionPolicy.isCurrentOrFuture(day, todayUtc)) {
                continue;
            }
            // metric_1m 无 RLS，先按租户列出分区内存在的 tenant_id；
            // host/project 启用了 FORCE RLS，必须逐租户建立 TenantContext 检查其项目结束时间。
            List<UUID> tenants = jdbc.queryForList(
                    "select distinct tenant_id from " + partition, UUID.class);
            boolean shouldDrop;
            if (tenants.isEmpty()) {
                shouldDrop = MetricRetentionPolicy.isEmptyPartitionExpired(day, todayUtc, retentionAfterEndDays);
            } else {
                boolean hasActiveData = false;
                for (UUID tenantId : tenants) {
                    Boolean active = TenantContext.callAs(tenantId.toString(), "metric-partition-maintainer", () ->
                            jdbc.queryForObject(
                                    "select exists (select 1 from " + partition + " m "
                                            + "join host h on h.id = m.host_id and h.tenant_id = m.tenant_id "
                                            + "join project p on p.id = h.project_id and p.tenant_id = h.tenant_id "
                                            + "where m.tenant_id = ? and p.end_date >= ? limit 1)",
                                    Boolean.class, tenantId, minProjectEndDate));
                    if (Boolean.TRUE.equals(active)) {
                        hasActiveData = true;
                        break;
                    }
                }
                shouldDrop = !hasActiveData;
            }
            if (shouldDrop) {
                jdbc.execute("drop table if exists " + partition);
                knownPartitions.remove(day);
                dropped.add(partition);
                log.info("dropped expired metric_1m partition {}", partition);
            }
        }
        return dropped;
    }
}
