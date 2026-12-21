package com.cma.perf.app;

import com.cma.common.BizException;
import com.cma.common.CustomerScope;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.perf.domain.HostMetrics;
import com.cma.perf.domain.HostMetricsRepository;
import com.cma.perf.domain.MetricGap;
import com.cma.perf.domain.MetricNames;
import com.cma.perf.domain.MetricSeries;
import com.cma.perf.domain.MetricSeriesPoint;
import com.cma.perf.domain.MetricStat;
import com.cma.perf.domain.MetricStatCalculator;
import com.cma.perf.domain.MetricWindow;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 主机详情性能查询（T3-16，P-02 ~ P-04）：
 * 返回指定周期（7/14/30 天，默认 14）的 1 分钟序列、按同一窗口与口径计算的 avg/p95/peak 统计值，
 * 以及 T3-14 断点检测/持久化后的缺失时段列表。
 */
@Service
public class HostMetricsQueryService {

    private final HostMetricsRepository repository;
    private final MetricGapService gaps;
    private final Clock clock;

    public HostMetricsQueryService(HostMetricsRepository repository, MetricGapService gaps, Clock clock) {
        this.repository = repository;
        this.gaps = gaps;
        this.clock = clock;
    }

    public HostMetrics query(UUID tenantId, UUID projectId, UUID hostId, Integer days, String metricsParam) {
        CustomerScope.requireFrozen();
        int windowDays = normalizeDays(days);
        List<String> metrics = parseMetrics(metricsParam);
        if (!repository.hostExists(tenantId, projectId, hostId)) {
            throw new BizException(ErrorCode.NOT_FOUND, "主机不存在");
        }
        Instant to = clock.instant();
        Instant from = to.minus(Duration.ofDays(windowDays));
        Map<String, List<MetricSeriesPoint>> seriesByMetric =
                repository.findSeries(tenantId, hostId, metrics, from, to);

        List<MetricSeries> series = new ArrayList<>(metrics.size());
        List<MetricStat> stats = new ArrayList<>();
        for (String metric : metrics) {
            List<MetricSeriesPoint> points = seriesByMetric.getOrDefault(metric, List.of());
            series.add(new MetricSeries(metric, points));
            if (!points.isEmpty()) {
                double[] avgValues = new double[points.size()];
                double[] maxValues = new double[points.size()];
                for (int i = 0; i < points.size(); i++) {
                    avgValues[i] = points.get(i).avg();
                    maxValues[i] = points.get(i).max();
                }
                stats.add(new MetricStat(tenantId, hostId, metric, windowDays,
                        MetricStatCalculator.average(avgValues),
                        MetricStatCalculator.percentileCont(avgValues, 0.95),
                        MetricStatCalculator.peak(maxValues)));
            }
        }
        List<MetricGap> detected = new ArrayList<>(
                gaps.detectAndPersistForHost(tenantId, projectId, hostId, from, to));
        detected.sort(Comparator.comparing(MetricGap::startTs));
        return new HostMetrics(hostId, windowDays, from, to, series, stats, detected);
    }

    private static int normalizeDays(Integer days) {
        try {
            return MetricWindow.normalize(days == null ? 0 : days);
        } catch (IllegalArgumentException e) {
            throw invalid("days", "周期仅支持 7、14、30 天");
        }
    }

    private static List<String> parseMetrics(String metricsParam) {
        if (metricsParam == null || metricsParam.isBlank()) {
            return MetricNames.ORDERED;
        }
        Set<String> requested = new LinkedHashSet<>();
        for (String token : metricsParam.split(",")) {
            String metric = token.trim();
            if (metric.isEmpty()) {
                continue;
            }
            if (!MetricNames.isValid(metric)) {
                throw invalid("metrics", "指标不合法: " + metric);
            }
            requested.add(metric);
        }
        if (requested.isEmpty()) {
            throw invalid("metrics", "指标不合法");
        }
        List<String> ordered = new ArrayList<>();
        for (String metric : MetricNames.ORDERED) {
            if (requested.contains(metric)) {
                ordered.add(metric);
            }
        }
        return ordered;
    }

    private static BizException invalid(String field, String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message, List.of(new FieldViolation(field, message)));
    }
}
