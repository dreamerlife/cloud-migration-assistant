package com.cma.perf.domain;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * PRD 3.3.1 全部 9 种主机负载与状态标签判定器（纯领域规则，T3-15，P-04）。
 * 刷新时仅重算性能/生命周期/应用归属类 5 种标签，完整保留 T3-03/T3-08/T3-09/T2-07 写入的非性能标签。
 */
public final class HostFlagEvaluator {

    public static final double IDLE_MIN_SPAN_DAYS = 7.0;
    public static final double IDLE_CPU_P95_MAX = 5.0;
    public static final double IDLE_MEM_P95_MAX = 20.0;
    public static final double HIGH_LOAD_CPU_P95_MIN = 80.0;
    public static final double HIGH_LOAD_MEM_P95_MIN = 85.0;
    public static final double DISK_BOTTLENECK_P95_MIN = 80.0;

    private final OsLifecycleCatalog osCatalog;

    public HostFlagEvaluator(OsLifecycleCatalog osCatalog) {
        this.osCatalog = osCatalog;
    }

    public List<String> evaluate(Input input, LocalDate todayUtc) {
        EnumSet<HostFlag> flags = EnumSet.noneOf(HostFlag.class);
        Set<String> unknownPreserved = new LinkedHashSet<>();

        // 1) 保留既有非性能状态标签（依赖不完整 / 未采集 / 清单外 / 采集失败）
        if (input.existingFlags() != null) {
            for (String existing : input.existingFlags()) {
                if (existing == null || existing.isBlank()) {
                    continue;
                }
                var parsed = HostFlag.fromLabelOrCode(existing);
                if (parsed.isPresent()) {
                    if (!parsed.get().computedByPerf()) {
                        flags.add(parsed.get());
                    }
                } else {
                    unknownPreserved.add(existing.trim());
                }
            }
        }
        // 若显式传入最近一次采集失败状态，覆盖采集失败标签
        if (Boolean.TRUE.equals(input.lastCollectFailed())) {
            flags.add(HostFlag.COLLECT_FAILED);
        } else if (Boolean.FALSE.equals(input.lastCollectFailed())) {
            flags.remove(HostFlag.COLLECT_FAILED);
        }

        // 2) 闲置：有效采集跨度 >= 7 天 且 CPU P95 < 5% 且 内存 P95 < 20%
        if (input.collectionSpanDays() >= IDLE_MIN_SPAN_DAYS
                && input.cpuP95() != null && input.cpuP95() < IDLE_CPU_P95_MAX
                && input.memP95() != null && input.memP95() < IDLE_MEM_P95_MAX) {
            flags.add(HostFlag.IDLE);
        }

        // 3) 高负载：CPU P95 >= 80% 或 内存 P95 >= 85%
        if ((input.cpuP95() != null && input.cpuP95() >= HIGH_LOAD_CPU_P95_MIN)
                || (input.memP95() != null && input.memP95() >= HIGH_LOAD_MEM_P95_MIN)) {
            flags.add(HostFlag.HIGH_LOAD);
        }

        // 4) 磁盘瓶颈：磁盘使用率 P95 >= 80%
        if (input.diskUsedP95() != null && input.diskUsedP95() >= DISK_BOTTLENECK_P95_MIN) {
            flags.add(HostFlag.DISK_BOTTLENECK);
        }

        // 5) 系统停止维护：对照内置 OS 生命周期表（EOL <= todayUtc）
        if (osCatalog.isEndOfLife(input.osName(), input.osVersion(), todayUtc)) {
            flags.add(HostFlag.OS_EOL);
        }

        // 6) 未归属应用：app_id 为空
        if (input.appIdNull()) {
            flags.add(HostFlag.UNASSIGNED_APP);
        }

        List<String> out = new ArrayList<>(flags.size() + unknownPreserved.size());
        for (HostFlag f : flags) {
            out.add(f.label());
        }
        out.addAll(unknownPreserved);
        return out;
    }

    /** 主机标签判定输入 */
    public record Input(
            Double cpuP95,
            Double memP95,
            Double diskUsedP95,
            double collectionSpanDays,
            String osName,
            String osVersion,
            boolean appIdNull,
            Collection<String> existingFlags,
            Boolean lastCollectFailed) {}
}
