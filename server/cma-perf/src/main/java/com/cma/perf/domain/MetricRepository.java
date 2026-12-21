package com.cma.perf.domain;

import java.util.List;

/** metric_1m 批量写入仓储端口 */
public interface MetricRepository {

    /** 使用 PostgreSQL COPY + 幂等 upsert 批量写入指标行，返回实际写入行数 */
    int copyUpsert(List<MetricRow> rows);
}
