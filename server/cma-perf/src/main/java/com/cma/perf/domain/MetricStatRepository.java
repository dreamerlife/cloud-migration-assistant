package com.cma.perf.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** metric_stat 计算与查询仓储端口（表启用 FORCE ROW LEVEL SECURITY） */
public interface MetricStatRepository {

    /** 按项目与窗口 [now - windowDays, now] 计算并 upsert metric_stat，返回写入/更新行数 */
    int recomputeForProject(UUID tenantId, UUID projectId, int windowDays, Instant now);

    /** 按主机与窗口 [now - windowDays, now] 计算并 upsert metric_stat，返回写入/更新行数 */
    int recomputeForHost(UUID tenantId, UUID hostId, int windowDays, Instant now);

    /** 查询单台主机全部指标最新统计值（供 T3-15/T3-16/T4-12 复用） */
    List<MetricStat> findByHost(UUID tenantId, UUID hostId);

    /** 查询项目下全部主机的最新统计值，按 hostId 分组 */
    Map<UUID, List<MetricStat>> findByProject(UUID tenantId, UUID projectId);
}
