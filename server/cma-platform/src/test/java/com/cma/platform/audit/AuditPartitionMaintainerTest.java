package com.cma.platform.audit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 审计分区维护：预建当月与下月分区、只删除超出保留期的分区 */
@ExtendWith(MockitoExtension.class)
class AuditPartitionMaintainerTest {

    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;

    private AuditPartitionMaintainer maintainer() {
        return new AuditPartitionMaintainer(jdbc, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsPartitionForMonth() {
        maintainer().ensurePartition(YearMonth.of(2027, 1));

        verify(jdbc).execute("create table if not exists audit_log_202701 partition of audit_log"
                + " for values from ('2027-01-01') to ('2027-02-01')");
    }

    @Test
    void maintainsCurrentAndNextMonth() {
        when(jdbc.queryForList(anyString(), eq(String.class))).thenReturn(List.of());

        maintainer().maintain();

        verify(jdbc).execute("create table if not exists audit_log_202612 partition of audit_log"
                + " for values from ('2026-12-01') to ('2027-01-01')");
        verify(jdbc).execute("create table if not exists audit_log_202701 partition of audit_log"
                + " for values from ('2027-01-01') to ('2027-02-01')");
    }

    @Test
    void dropsOnlyExpiredPartitions() {
        when(jdbc.queryForList(anyString(), eq(String.class)))
                .thenReturn(List.of("audit_log_202601", "audit_log_202611", "audit_log_202612"));

        maintainer().dropExpiredPartitions(YearMonth.of(2026, 12));

        verify(jdbc).execute("drop table if exists audit_log_202601");
        verify(jdbc, never()).execute("drop table if exists audit_log_202611");
        verify(jdbc, never()).execute("drop table if exists audit_log_202612");
    }
}
