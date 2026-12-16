-- 节点注册与长连接（T1-08，架构 7.3、3.3）：
-- 节点按项目注册（用户决定：node 表增加 project_id），注册令牌 24 小时单次有效，
-- 上报按 (node_id, seq) 幂等入账。

alter table node add column if not exists project_id uuid references project(id);
alter table node add column if not exists registered_at timestamptz;
alter table node add column if not exists cert_serial varchar(64);
alter table node add column if not exists last_seq bigint not null default 0;
alter table node add column if not exists revoked_at timestamptz;

create index if not exists node_project_idx on node (tenant_id, project_id, last_seen desc);

comment on column node.project_id is '节点归属项目；注册时写入，接口按项目角色校验';

-- 注册令牌：节点用它换取 mTLS 证书。注册请求尚无租户上下文，因此不启用行级安全，
-- 与 invitation 同理，仓储显式带租户条件。
create table node_registration_token (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    token_hash varchar(64) not null unique,
    mode varchar(16) not null,                       -- collect | migrate
    expires_at timestamptz not null,
    used_at timestamptz,
    created_by uuid not null,
    created_at timestamptz not null default now()
);

create index node_registration_token_idx on node_registration_token (tenant_id, project_id, created_at desc);

-- 上报序号账本：同一节点同一序号只入账一次，控制台据此幂等处理（架构 9 断连续传）。
create table node_upload (
    node_id uuid not null references node(id),
    tenant_id uuid not null,
    seq bigint not null,
    kind varchar(32) not null,
    received_at timestamptz not null default now(),
    primary key (node_id, seq)
);

create index node_upload_received_idx on node_upload (received_at);

alter table node_upload enable row level security;
create policy tenant_isolation on node_upload
    using (tenant_id = current_setting('app.tenant_id')::uuid);
