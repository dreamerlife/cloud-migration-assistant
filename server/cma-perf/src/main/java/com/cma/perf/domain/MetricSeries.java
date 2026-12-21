package com.cma.perf.domain;

import java.util.List;

/** 单指标时间序列（按时间升序） */
public record MetricSeries(String metric, List<MetricSeriesPoint> points) {

    public MetricSeries {
        points = points == null ? List.of() : List.copyOf(points);
    }
}
