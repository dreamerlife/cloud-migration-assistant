-- 凭据元数据（T2-01）：控制台只保存别名与必要元数据，凭据明文只在节点 vault 加密保存。
-- 表启用并强制行级安全，与 V6 的 tenant_isolation 策略保持一致。

create table credential (
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    alias varchar(64) not null,
    credential_type varchar(32) not null,              -- ssh_password | ssh_key | winrm_password
    node_id uuid not null references node(id),
    auto_delete boolean not null default false,        -- 任务完成后自动删除
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    primary key (project_id, alias)
);

create index credential_node_idx on credential (tenant_id, node_id);

comment on table credential is '凭据元数据（T2-01）：控制台只保存别名与必要元数据，不保存凭据明文';
comment on column credential.auto_delete is '任务完成后自动删除';

alter table credential enable row level security;
create policy tenant_isolation on credential using
    (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
alter table credential force row level security;
