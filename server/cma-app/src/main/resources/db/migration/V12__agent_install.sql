-- Agent 安装令牌与能力回退字段（T3-02，D-03、ADR-10）：
-- 令牌表只保存 SHA-256 摘要（7 天有效期），启用并强制行级安全；
-- host 表追加 Agent 能力回退状态，便于统计回退系统数量。

create table agent_install_token (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    node_id uuid,
    token_hash varchar(64) not null unique,
    max_uses int not null default 1,
    used_count int not null default 0,
    expires_at timestamptz not null,
    created_by uuid not null,
    created_at timestamptz not null default now()
);

create index agent_install_token_project_idx
    on agent_install_token (tenant_id, project_id, created_at desc);

alter table agent_install_token enable row level security;
alter table agent_install_token force row level security;
create policy tenant_isolation on agent_install_token using
    (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

alter table host add column if not exists agent_mode varchar(32);
alter table host add column if not exists agent_fallback boolean not null default false;
alter table host add column if not exists agent_fallback_reason varchar(255);

comment on table agent_install_token is 'Agent 安装令牌（只存 SHA-256 摘要，7 天有效期）';
comment on column host.agent_mode is 'Agent 采集模式：ebpf+poll / poll';
comment on column host.agent_fallback is '是否因内核/BTF/权限原因回退到 1 秒轮询模式';
comment on column host.agent_fallback_reason is 'Agent 回退原因摘要';
