package com.cma.perf.domain;

import java.util.Set;

/** 支持的性能统计周期窗口（天）：7 / 14 / 30，默认 14（P-01 / P-02） */
public final class MetricWindow {

    public static final int DEFAULT_DAYS = 14;
    public static final Set<Integer> SUPPORTED_DAYS = Set.of(7, 14, 30);

    private MetricWindow() {}

    /** 校验并返回周期天数；0 或负数回退默认 14 天，其他非法值抛 IllegalArgumentException */
    public static int normalize(int days) {
        if (days <= 0) {
            return DEFAULT_DAYS;
        }
        if (!SUPPORTED_DAYS.contains(days)) {
            throw new IllegalArgumentException("unsupported metric window days: " + days + " (allowed: 7, 14, 30)");
        }
        return days;
    }
}
