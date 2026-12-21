package com.cma.perf.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.perf.domain.HostMetrics;
import com.cma.perf.domain.HostMetricsRepository;
import com.cma.perf.domain.MetricGap;
import com.cma.perf.domain.MetricNames;
import com.cma.perf.domain.MetricSeriesPoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HostMetricsQueryServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-21T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();

    @Mock
    private HostMetricsRepository repository;
    @Mock
    private MetricGapService gaps;

    @Test
    void returnsSeriesStatsAndGapsForDefaultWindow() {
        when(repository.hostExists(TENANT, PROJECT, HOST)).thenReturn(true);
        List<MetricSeriesPoint> cpuPoints = List.of(
                new MetricSeriesPoint(NOW.minusSeconds(300), 10, 12),
                new MetricSeriesPoint(NOW.minusSeconds(240), 20, 22),
                new MetricSeriesPoint(NOW.minusSeconds(180), 30, 32),
                new MetricSeriesPoint(NOW.minusSeconds(120), 40, 42),
                new MetricSeriesPoint(NOW.minusSeconds(60), 50, 52));
        when(repository.findSeries(eq(TENANT), eq(HOST), any(), eq(NOW.minusSeconds(14 * 86400L)), eq(NOW)))
                .thenReturn(Map.of(MetricNames.CPU, cpuPoints));
        MetricGap gap = new MetricGap(UUID.randomUUID(), TENANT, PROJECT, HOST,
                NOW.minusSeconds(3600), NOW.minusSeconds(600));
        when(gaps.detectAndPersistForHost(TENANT, PROJECT, HOST, NOW.minusSeconds(14 * 86400L), NOW))
                .thenReturn(List.of(gap));

        HostMetricsQueryService service = new HostMetricsQueryService(repository, gaps, CLOCK);
        HostMetrics result = service.query(TENANT, PROJECT, HOST, null, null);

        assertEquals(HOST, result.hostId());
        assertEquals(14, result.days());
        assertEquals(NOW.minusSeconds(14 * 86400L), result.from());
        assertEquals(NOW, result.to());
        assertEquals(9, result.series().size());
        assertEquals(MetricNames.ORDERED, result.series().stream().map(s -> s.metric()).toList());
        assertEquals(cpuPoints, result.series().get(0).points());
        assertEquals(1, result.stats().size());
        assertEquals("cpu", result.stats().get(0).metric());
        assertEquals(14, result.stats().get(0).windowDays());
        assertEquals(30.0, result.stats().get(0).avg(), 1e-9);
        assertEquals(48.0, result.stats().get(0).p95(), 1e-9);
        assertEquals(52.0, result.stats().get(0).peak(), 1e-9);
        assertEquals(List.of(gap), result.gaps());
    }

    @Test
    void filtersMetricsAndSupportsSevenOrThirtyDays() {
        when(repository.hostExists(TENANT, PROJECT, HOST)).thenReturn(true);
        when(repository.findSeries(eq(TENANT), eq(HOST), any(), eq(NOW.minusSeconds(7 * 86400L)), eq(NOW)))
                .thenReturn(Map.of());
        when(gaps.detectAndPersistForHost(TENANT, PROJECT, HOST, NOW.minusSeconds(7 * 86400L), NOW))
                .thenReturn(List.of());

        HostMetricsQueryService service = new HostMetricsQueryService(repository, gaps, CLOCK);
        HostMetrics result = service.query(TENANT, PROJECT, HOST, 7, " mem , cpu ");

        assertEquals(7, result.days());
        assertEquals(List.of("cpu", "mem"), result.series().stream().map(s -> s.metric()).toList());
        assertTrue(result.stats().isEmpty());

        when(repository.findSeries(eq(TENANT), eq(HOST), any(), eq(NOW.minusSeconds(30 * 86400L)), eq(NOW)))
                .thenReturn(Map.of());
        when(gaps.detectAndPersistForHost(TENANT, PROJECT, HOST, NOW.minusSeconds(30 * 86400L), NOW))
                .thenReturn(List.of());
        assertEquals(30, service.query(TENANT, PROJECT, HOST, 30, null).days());
    }

    @Test
    void rejectsMissingHostInvalidDaysAndInvalidMetrics() {
        HostMetricsQueryService service = new HostMetricsQueryService(repository, gaps, CLOCK);
        when(repository.hostExists(TENANT, PROJECT, HOST)).thenReturn(false);
        BizException missing = assertThrows(BizException.class,
                () -> service.query(TENANT, PROJECT, HOST, 14, "cpu"));
        assertEquals(ErrorCode.NOT_FOUND, missing.errorCode());

        BizException badDays = assertThrows(BizException.class,
                () -> service.query(TENANT, PROJECT, HOST, 10, "cpu"));
        assertEquals(ErrorCode.BAD_REQUEST, badDays.errorCode());

        BizException badMetric = assertThrows(BizException.class,
                () -> service.query(TENANT, PROJECT, HOST, 14, "cpu,unknown"));
        assertEquals(ErrorCode.BAD_REQUEST, badMetric.errorCode());
        verify(gaps, never()).detectAndPersistForHost(any(), any(), any(), any(), any());
    }
}
