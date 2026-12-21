package com.cma.perf.api;

import com.cma.perf.domain.HostMetrics;
import com.cma.perf.domain.MetricGap;
import com.cma.perf.domain.MetricSeries;
import com.cma.perf.domain.MetricSeriesPoint;
import com.cma.perf.domain.MetricStat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** 主机性能查询接口响应（T3-16，P-02 ~ P-04） */
public final class HostMetricsDtos {

    private HostMetricsDtos() {}

    public record HostMetricPointResponse(Instant ts, double avg, double max) {

        public static HostMetricPointResponse of(MetricSeriesPoint point) {
            return new HostMetricPointResponse(point.ts(), point.avg(), point.max());
        }
    }

    public record HostMetricSeriesResponse(String metric, List<HostMetricPointResponse> points) {

        public static HostMetricSeriesResponse of(MetricSeries series) {
            return new HostMetricSeriesResponse(series.metric(),
                    series.points().stream().map(HostMetricPointResponse::of).toList());
        }
    }

    public record HostMetricStatResponse(String metric, int windowDays, double avg, double p95, double peak) {

        public static HostMetricStatResponse of(MetricStat stat) {
            return new HostMetricStatResponse(stat.metric(), stat.windowDays(), stat.avg(), stat.p95(), stat.peak());
        }
    }

    public record MetricGapResponse(Instant startTs, Instant endTs) {

        public static MetricGapResponse of(MetricGap gap) {
            return new MetricGapResponse(gap.startTs(), gap.endTs());
        }
    }

    public record HostMetricsResponse(UUID hostId, int days, Instant from, Instant to,
                                      List<HostMetricSeriesResponse> series,
                                      List<HostMetricStatResponse> stats,
                                      List<MetricGapResponse> gaps) {

        public static HostMetricsResponse of(HostMetrics metrics) {
            return new HostMetricsResponse(
                    metrics.hostId(), metrics.days(), metrics.from(), metrics.to(),
                    metrics.series().stream().map(HostMetricSeriesResponse::of).toList(),
                    metrics.stats().stream().map(HostMetricStatResponse::of).toList(),
                    metrics.gaps().stream().map(MetricGapResponse::of).toList());
        }
    }
}
