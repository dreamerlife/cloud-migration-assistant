package com.cma.perf.domain;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricRetentionPolicyTest {

    @Test
    void formatsAndParsesPartitionNames() {
        LocalDate day = LocalDate.of(2026, 12, 20);
        assertEquals("metric_1m_20261220", MetricRetentionPolicy.partitionName(day));
        assertEquals(Optional.of(day), MetricRetentionPolicy.parsePartitionDate("metric_1m_20261220"));
        assertEquals(Optional.empty(), MetricRetentionPolicy.parsePartitionDate("metric_1m_bad"));
    }

    @Test
    void ensuresTodayPlusThreeDaysAhead() {
        LocalDate today = LocalDate.of(2026, 12, 20);
        List<LocalDate> dates = MetricRetentionPolicy.datesToEnsure(today, 3);
        assertEquals(List.of(
                LocalDate.of(2026, 12, 20),
                LocalDate.of(2026, 12, 21),
                LocalDate.of(2026, 12, 22),
                LocalDate.of(2026, 12, 23)), dates);
    }

    @Test
    void checksEmptyExpiryAndProtectsCurrentOrFuture() {
        LocalDate today = LocalDate.of(2026, 12, 20);
        assertTrue(MetricRetentionPolicy.isCurrentOrFuture(today, today));
        assertTrue(MetricRetentionPolicy.isCurrentOrFuture(today.plusDays(1), today));
        assertFalse(MetricRetentionPolicy.isCurrentOrFuture(today.minusDays(1), today));

        // upperBound = (today - 31) + 1 = today - 30 <= today - 30 -> expired
        assertTrue(MetricRetentionPolicy.isEmptyPartitionExpired(today.minusDays(31), today, 30));
        // upperBound = (today - 30) + 1 = today - 29 > today - 30 -> kept
        assertFalse(MetricRetentionPolicy.isEmptyPartitionExpired(today.minusDays(30), today, 30));
        assertFalse(MetricRetentionPolicy.isEmptyPartitionExpired(today, today, 30));
    }
}
