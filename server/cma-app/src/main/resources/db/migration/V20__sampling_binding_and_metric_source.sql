-- 轨道 A-04：采样目标绑定与指标来源追溯。旧 metric_1m 行 source 为空串（来源未知）。
create unique index if not exists ux_collect_task_scope on collect_task (tenant_id, project_id, id);

create table perf_sampling_binding (
    tenant_id uuid not null,
    project_id uuid not null,
    task_id uuid not null,
    target varchar(253) not null,
    host_id uuid not null,
    created_at timestamptz not null default now(),
    primary key (tenant_id, task_id, target),
    foreign key (tenant_id, project_id, task_id) references collect_task (tenant_id, project_id, id) on delete cascade,
    foreign key (tenant_id, project_id, host_id) references host (tenant_id, project_id, id)
);

create index ix_perf_sampling_binding_task on perf_sampling_binding (tenant_id, project_id, task_id);

alter table perf_sampling_binding enable row level security;
alter table perf_sampling_binding force row level security;
create policy tenant_isolation on perf_sampling_binding
    using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

alter table metric_1m add column if not exists source varchar(16) not null default '';
