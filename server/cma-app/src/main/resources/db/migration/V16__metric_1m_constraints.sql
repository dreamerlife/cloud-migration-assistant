-- T3-12 指标入库（P-01）：为按天分区表 metric_1m 增加唯一索引以支持 COPY + 幂等 upsert，
-- 并加速按租户/主机/指标/时间范围查询。metric_1m 保持不启用 RLS，由仓储层显式校验与过滤 tenant_id。

create unique index if not exists ux_metric_1m_tenant_host_metric_ts
    on metric_1m (tenant_id, host_id, metric, ts);
