-- 轨道 A-00。旧 vault 记录的版本为空串。历史任务缺少版本绑定，不触发延迟删除。
alter table credential
    add column credential_version varchar(36) not null default '',
    add column vault_versioned boolean not null default false,
    add column cleanup_status varchar(12) not null default 'ready'
        check (cleanup_status in ('ready', 'deleting', 'failed'));

alter table collect_task add column sampling_skips jsonb not null default '[]'
    check (jsonb_typeof(sampling_skips) = 'array');

comment on column collect_task.options is
    'credentialAlias、jumpHosts、items、perfDays、concurrency、samplingEnabled（缺省关闭）、credentialVersions（仅内部版本绑定）';

-- 复合外键同时约束租户、项目和任务所属节点。按租户筛选不能替代关联完整性。
create unique index ux_collect_task_sampling_scope on collect_task (tenant_id, project_id, node_id, id);
create unique index ux_host_sampling_scope on host (tenant_id, project_id, id);

create table perf_sampling (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null,
    task_id uuid not null,
    node_id uuid not null,
    host_id uuid not null,
    target varchar(253) not null,
    method varchar(8) not null check (method in ('ssh', 'winrm')),
    status varchar(16) not null check (status in
        ('pending', 'running', 'degraded', 'stopping', 'completed', 'stopped', 'failed')),
    desired_status varchar(16) not null check (desired_status in ('running', 'stopped')),
    revision bigint not null check (revision > 0),
    started_at timestamptz not null,
    expires_at timestamptz not null,
    issued_at timestamptz not null,
    authorized_until timestamptz not null,
    last_sampled_at timestamptz,
    failure_count int not null default 0 check (failure_count >= 0),
    failure_reason varchar(64),
    stop_reason varchar(32) check (stop_reason in ('manual', 'project_archived', 'agent_takeover')),
    updated_at timestamptz not null default now(),
    foreign key (tenant_id, project_id, node_id, task_id) references collect_task (tenant_id, project_id, node_id, id),
    foreign key (tenant_id, project_id, host_id) references host (tenant_id, project_id, id),
    unique (tenant_id, task_id, host_id),
    check (started_at <= issued_at and issued_at < expires_at),
    check (authorized_until = least(issued_at + interval '90 minutes', expires_at)),
    check ((status in ('stopping', 'stopped')) = (stop_reason is not null)),
    check ((status in ('pending', 'running', 'degraded')) = (desired_status = 'running'))
);

create unique index ux_perf_sampling_active_host on perf_sampling (tenant_id, project_id, host_id)
    where status in ('pending', 'running', 'degraded', 'stopping');
create index ix_perf_sampling_node on perf_sampling (tenant_id, project_id, node_id, status);

alter table perf_sampling enable row level security;
alter table perf_sampling force row level security;
create policy tenant_isolation on perf_sampling
    using (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
