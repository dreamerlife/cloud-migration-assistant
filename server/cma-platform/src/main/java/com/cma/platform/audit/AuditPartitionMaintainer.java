package com.cma.platform.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 审计日志分区维护（T1-06）：每月预建下月分区，删除超出保留期的分区（PRD 第 4 章：保留 ≥ 180 天）。
 * 每日 02:10 执行一次，重复执行幂等。
 */
@Component
public class AuditPartitionMaintainer {

    private static final Logger log = LoggerFactory.getLogger(AuditPartitionMaintainer.class);
    private static final DateTimeFormatter PARTITION_SUFFIX = DateTimeFormatter.ofPattern("yyyyMM");
    private static final int RETENTION_DAYS = 180;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public AuditPartitionMaintainer(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Scheduled(cron = "0 10 2 * * *")
    public void maintain() {
        YearMonth current = YearMonth.now(clock);
        ensurePartition(current);
        ensurePartition(current.plusMonths(1));
        dropExpiredPartitions(current);
    }

    /** 幂等创建指定月份的分区 */
    void ensurePartition(YearMonth month) {
        String name = "audit_log_" + month.format(PARTITION_SUFFIX);
        LocalDate from = month.atDay(1);
        LocalDate to = month.plusMonths(1).atDay(1);
        jdbc.execute("create table if not exists " + name + " partition of audit_log for values from ('"
                + from + "') to ('" + to + "')");
    }

    /** 删除上界早于"今天 - 180 天"的分区 */
    void dropExpiredPartitions(YearMonth current) {
        LocalDate threshold = LocalDate.now(clock).minusDays(RETENTION_DAYS);
        List<String> partitions = jdbc.queryForList("""
                select c.relname
                from pg_class c
                join pg_inherits i on i.inhrelid = c.oid
                join pg_class p on p.oid = i.inhparent
                where p.relname = 'audit_log' and c.relname ~ '^audit_log_[0-9]{6}$'
                """, String.class);
        for (String partition : partitions) {
            YearMonth month = YearMonth.parse(partition.substring("audit_log_".length()), PARTITION_SUFFIX);
            if (month.plusMonths(1).atDay(1).isBefore(threshold)) {
                jdbc.execute("drop table if exists " + partition);
                log.info("dropped expired audit partition {}", partition);
            }
        }
    }
}
