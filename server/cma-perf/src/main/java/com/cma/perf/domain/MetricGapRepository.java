package com.cma.perf.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** metric_gap 仓储端口与时间序列时间戳读取接口 */
public interface MetricGapRepository {

    /** 查询主机在 [from, to] 内出现过的去重指标时间戳（显式按 tenant_id 过滤 metric_1m） */
    List<Instant> findDistinctTimestamps(UUID tenantId, UUID hostId, Instant from, Instant to);

    /** 原子替换主机在 [from, to] 内的缺失时段（幂等） */
    void replaceGaps(UUID tenantId, UUID projectId, UUID hostId, Instant from, Instant to, List<MetricGap> gaps);

    /** 查询主机在 [from, to] 内相交的缺失时段（按 start_ts 升序，供 T3-16 标灰渲染） */
    List<MetricGap> findByHost(UUID tenantId, UUID projectId, UUID hostId, Instant from, Instant to);
}
