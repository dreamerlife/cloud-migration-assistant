-- T3-14 断点补采（P-03）：持久化单台主机连续无指标超过 1 小时的缺失时段，
-- 供 T3-16 性能曲线在前端标灰渲染。启用并强制行级安全（FORCE ROW LEVEL SECURITY）。

create table metric_gap (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    host_id uuid not null references host(id),
    start_ts timestamptz not null,
    end_ts timestamptz not null,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique (tenant_id, host_id, start_ts)
);

create index if not exists idx_metric_gap_tenant_host_range
    on metric_gap (tenant_id, host_id, start_ts, end_ts);

alter table metric_gap enable row level security;
alter table metric_gap force row level security;
create policy tenant_isolation on metric_gap
    using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
