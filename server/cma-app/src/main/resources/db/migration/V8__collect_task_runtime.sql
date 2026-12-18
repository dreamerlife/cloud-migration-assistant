-- 采集任务运行时字段（T2-07）：失败明细（重试失败主机的依据）、重试来源、起止时间与更新时间。
-- 状态词表见 cma-common 的 CollectTaskStatus（pending / running / completed / failed / cancelled / stopped）。
-- collect_task 已在 V6 启用并强制行级安全，本次仅加列与索引，不改变租户隔离。

alter table collect_task
    add column failures jsonb not null default '[]'::jsonb,
    add column retry_of uuid references collect_task(id),
    add column started_at timestamptz,
    add column finished_at timestamptz,
    add column updated_at timestamptz not null default now();

create index collect_task_project_created_idx on collect_task (tenant_id, project_id, created_at desc);

comment on column collect_task.failures is '失败主机明细（HostFailure 数组：target/reason/detail），重试失败主机以此为准（T2-07）';
comment on column collect_task.retry_of is '重试任务对应的原任务标识（T2-07）';
comment on column collect_task.options is '采集选项：credentialAlias、jumpHosts、items、perfDays、concurrency（T2-07）';
