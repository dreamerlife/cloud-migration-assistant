package com.cma.perf.domain;

import java.util.Arrays;

/**
 * 确定性指标统计计算器（与 PostgreSQL {@code percentile_cont(0.95)} 线性插值口径完全一致）。
 * 供单元测试与离线基准核对使用。
 */
public final class MetricStatCalculator {

    private MetricStatCalculator() {}

    public static double average(double[] values) {
        requireNonEmpty(values);
        double sum = 0.0;
        for (double v : values) {
            sum += v;
        }
        return sum / values.length;
    }

    public static double peak(double[] values) {
        requireNonEmpty(values);
        double max = values[0];
        for (int i = 1; i < values.length; i++) {
            if (values[i] > max) {
                max = values[i];
            }
        }
        return max;
    }

    /**
     * 连续分位数（LINEAR interpolation），算法与 PostgreSQL percentile_cont(p) 等价：
     * pos = p * (n - 1); lo = floor(pos); hi = ceil(pos); val = s[lo] + (pos - lo) * (s[hi] - s[lo]).
     */
    public static double percentileCont(double[] values, double p) {
        requireNonEmpty(values);
        if (p < 0.0 || p > 1.0) {
            throw new IllegalArgumentException("percentile must be in [0, 1], got " + p);
        }
        double[] sorted = Arrays.copyOf(values, values.length);
        Arrays.sort(sorted);
        if (sorted.length == 1) {
            return sorted[0];
        }
        double pos = p * (sorted.length - 1);
        int lo = (int) Math.floor(pos);
        int hi = (int) Math.ceil(pos);
        if (lo == hi) {
            return sorted[lo];
        }
        return sorted[lo] + (pos - lo) * (sorted[hi] - sorted[lo]);
    }

    private static void requireNonEmpty(double[] values) {
        if (values == null || values.length == 0) {
            throw new IllegalArgumentException("values must not be empty");
        }
    }
}
