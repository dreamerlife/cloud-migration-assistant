-- 云 API 二次同步删除云上已不存在的主机后，记录短期删除墓碑，
-- 屏蔽在途或残留的 Agent 上报把主机重新创建为仅 Agent 来源的主机（默认 7 天过期，命中残留上报时滑动续期）。
-- 墓碑只保存主机标识与过期时间，不保存主机业务数据；仅云实例重新出现并创建主机时自动清除。
create table host_deletion_tombstone (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    identifier varchar(300) not null,
    deleted_at timestamptz not null,
    expires_at timestamptz not null,
    unique (tenant_id, project_id, identifier)
);

create index host_deletion_tombstone_expiry_idx
    on host_deletion_tombstone (tenant_id, project_id, expires_at);

alter table host_deletion_tombstone enable row level security;
alter table host_deletion_tombstone force row level security;
create policy tenant_isolation on host_deletion_tombstone using
    (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

comment on table host_deletion_tombstone is '云 API 清理主机后的短期删除墓碑：屏蔽残留 Agent 上报重建主机（7 天过期）';
comment on column host_deletion_tombstone.identifier is '主机标识：ip:<规范化 IP> 或 host:<小写主机名>';
comment on column host_deletion_tombstone.expires_at is '墓碑失效时间；命中残留 Agent 上报时滑动续期，超过后不再屏蔽 Agent 上报';
