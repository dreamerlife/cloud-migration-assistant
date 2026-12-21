package com.cma.perf.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 主机性能曲线查询端口（T3-16）；显式绑定 tenant_id/project_id，兼容 host FORCE RLS。 */
public interface HostMetricsRepository {

    /** 主机是否属于指定租户与项目（跨项目/跨租户返回 false，由应用层映射 40401） */
    boolean hostExists(UUID tenantId, UUID projectId, UUID hostId);

    /** 查询指定指标在 [from, to] 内的 1 分钟序列，按 metric 分组且组内按 ts 升序 */
    Map<String, List<MetricSeriesPoint>> findSeries(UUID tenantId, UUID hostId, List<String> metrics,
                                                    Instant from, Instant to);
}
