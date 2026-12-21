package com.cma.perf.domain;

import java.util.Optional;

/** PRD 3.3.1 全部 9 种主机标签统一代码与中文展示映射（与 host.flags 保持一致） */
public enum HostFlag {
    IDLE("idle", "闲置", true),
    HIGH_LOAD("high_load", "高负载", true),
    DISK_BOTTLENECK("disk_bottleneck", "磁盘瓶颈", true),
    OS_EOL("os_eol", "系统停止维护", true),
    UNASSIGNED_APP("unassigned_app", "未归属应用", true),
    INCOMPLETE_DEPENDENCY("incomplete_dependency", "依赖不完整", false),
    UNCOLLECTED("uncollected", "未采集", false),
    EXTRA("extra", "清单外", false),
    COLLECT_FAILED("collect_failed", "采集失败", false);

    private final String code;
    private final String label;
    private final boolean computedByPerf;

    HostFlag(String code, String label, boolean computedByPerf) {
        this.code = code;
        this.label = label;
        this.computedByPerf = computedByPerf;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    /** true 表示由 cma-perf 每次刷新重算；false 表示由 T3-03/T3-08/T3-09/T2-07 写入，刷新时须保留 */
    public boolean computedByPerf() {
        return computedByPerf;
    }

    public static Optional<HostFlag> fromLabelOrCode(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        String trimmed = value.trim();
        for (HostFlag flag : values()) {
            if (flag.label.equals(trimmed) || flag.code.equalsIgnoreCase(trimmed)) {
                return Optional.of(flag);
            }
        }
        return Optional.empty();
    }
}
