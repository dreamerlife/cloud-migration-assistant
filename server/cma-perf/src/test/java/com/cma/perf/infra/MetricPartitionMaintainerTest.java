package com.cma.perf.infra;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MetricPartitionMaintainerTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC);

    @Mock
    private JdbcTemplate jdbc;

    private MetricPartitionMaintainer maintainer;

    @BeforeEach
    void setUp() {
        maintainer = new MetricPartitionMaintainer(jdbc, CLOCK);
    }

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void ensuresTodayAndNextThreeUtcPartitionsIdempotently() {
        maintainer.ensureFuturePartitions(TODAY, 3);
        maintainer.ensureFuturePartitions(TODAY, 3);

        for (int i = 0; i <= 3; i++) {
            String name = "metric_1m_" + TODAY.plusDays(i).toString().replace("-", "");
            verify(jdbc, times(1)).execute(contains("create table if not exists " + name + " partition of metric_1m"));
        }
    }

    @Test
    void cachesPartitionOnlyAfterTransactionCommit() {
        LocalDate day = TODAY.plusDays(1);
        String name = "metric_1m_" + day.toString().replace("-", "");
        TransactionSynchronizationManager.initSynchronization();

        maintainer.ensurePartition(day);
        maintainer.ensurePartition(day);
        verify(jdbc, times(2)).execute(contains(name));

        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        syncs.forEach(TransactionSynchronization::afterCommit);
        maintainer.ensurePartition(day);
        verify(jdbc, times(2)).execute(contains(name));
    }

    @Test
    void maintainCreatesPartitionsAndIgnoresStartupFailure() {
        when(jdbc.queryForList(contains("join pg_inherits"), eq(String.class))).thenReturn(List.of());
        maintainer.maintain();
        for (int i = 0; i <= 3; i++) {
            String name = "metric_1m_" + TODAY.plusDays(i).toString().replace("-", "");
            verify(jdbc).execute(contains(name));
        }
    }

    @Test
    void startupFailureIsSwallowed() {
        doThrow(new IllegalStateException("db down")).when(jdbc).execute(contains("create table if not exists"));
        maintainer.onStartup();
        verify(jdbc, times(1)).execute(contains("create table if not exists"));
    }

    @Test
    void dropsExpiredEmptyAndInactivePartitionsButKeepsActiveAndCurrent() {
        LocalDate expiredEmpty = TODAY.minusDays(40);
        LocalDate expiredData = TODAY.minusDays(45);
        LocalDate activeOldData = TODAY.minusDays(42);
        String emptyName = partitionName(expiredEmpty);
        String expiredName = partitionName(expiredData);
        String activeName = partitionName(activeOldData);
        UUID tenant = UUID.randomUUID();
        when(jdbc.queryForList(contains("join pg_inherits"), eq(String.class))).thenReturn(List.of(
                emptyName, expiredName, activeName, "metric_1m_bad", partitionName(TODAY)));
        when(jdbc.queryForList(eq("select distinct tenant_id from " + emptyName), eq(UUID.class)))
                .thenReturn(List.of());
        when(jdbc.queryForList(eq("select distinct tenant_id from " + expiredName), eq(UUID.class)))
                .thenReturn(List.of(tenant));
        when(jdbc.queryForList(eq("select distinct tenant_id from " + activeName), eq(UUID.class)))
                .thenReturn(List.of(tenant));
        when(jdbc.queryForObject(contains(expiredName), eq(Boolean.class), eq(tenant), eq(TODAY.minusDays(30))))
                .thenReturn(false);
        when(jdbc.queryForObject(contains(activeName), eq(Boolean.class), eq(tenant), eq(TODAY.minusDays(30))))
                .thenReturn(true);

        List<String> dropped = maintainer.dropExpiredPartitions(TODAY, 30);

        assertEquals(List.of(emptyName, expiredName), dropped);
        verify(jdbc).execute("drop table if exists " + emptyName);
        verify(jdbc).execute("drop table if exists " + expiredName);
        verify(jdbc, times(0)).execute("drop table if exists " + activeName);
        verify(jdbc, times(0)).execute("drop table if exists " + partitionName(TODAY));
    }

    private static String partitionName(LocalDate day) {
        return "metric_1m_" + day.toString().replace("-", "");
    }
}
