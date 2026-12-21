package com.cma.perf.domain;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * metric_1m 按天分区命名与保留策略（纯领域规则，T3-12）。
 * 预建范围：今天（UTC）起未来 3 天；过期判定：分区上界 <= 今天 - 30 天（空分区），
 * 或分区内已无任何「项目采集周期结束时间 + 30 天 >= 今天」的有效数据。
 */
public final class MetricRetentionPolicy {

    public static final String PARTITION_PREFIX = "metric_1m_";
    public static final int DEFAULT_PRE_CREATE_DAYS = 3;
    public static final int DEFAULT_RETENTION_AFTER_END_DAYS = 30;
    private static final DateTimeFormatter SUFFIX = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final Pattern NAME_PATTERN = Pattern.compile("^metric_1m_([0-9]{8})$");

    private MetricRetentionPolicy() {}

    public static String partitionName(LocalDate utcDate) {
        return PARTITION_PREFIX + utcDate.format(SUFFIX);
    }

    public static Optional<LocalDate> parsePartitionDate(String partitionName) {
        if (partitionName == null) {
            return Optional.empty();
        }
        var matcher = NAME_PATTERN.matcher(partitionName);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        return Optional.of(LocalDate.parse(matcher.group(1), SUFFIX));
    }

    /** 返回 [today, today + preCreateDays] 共 preCreateDays + 1 个 UTC 日期 */
    public static List<LocalDate> datesToEnsure(LocalDate todayUtc, int preCreateDays) {
        int days = Math.max(0, preCreateDays);
        List<LocalDate> out = new ArrayList<>(days + 1);
        for (int i = 0; i <= days; i++) {
            out.add(todayUtc.plusDays(i));
        }
        return out;
    }

    /** 判断空分区是否已过保留期（上界 <= todayUtc - retentionAfterEndDays） */
    public static boolean isEmptyPartitionExpired(LocalDate partitionDate, LocalDate todayUtc,
                                                  int retentionAfterEndDays) {
        LocalDate upperBound = partitionDate.plusDays(1);
        if (upperBound.isAfter(todayUtc)) {
            return false;
        }
        LocalDate threshold = todayUtc.minusDays(Math.max(0, retentionAfterEndDays));
        return !upperBound.isAfter(threshold);
    }

    /** 判断某分区是否处于今天或未来（禁止删除） */
    public static boolean isCurrentOrFuture(LocalDate partitionDate, LocalDate todayUtc) {
        return partitionDate.plusDays(1).isAfter(todayUtc);
    }
}
