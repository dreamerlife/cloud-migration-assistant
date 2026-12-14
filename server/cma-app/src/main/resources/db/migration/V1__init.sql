-- 核心表（架构 5.1）。所有业务表带 tenant_id 并启用行级安全（架构 5.4）。

create table tenant (
    id uuid primary key,
    name varchar(128) not null,
    created_at timestamptz not null default now()
);

create table app_user (
    id uuid primary key,
    tenant_id uuid not null references tenant(id),
    email varchar(255) not null,
    name varchar(64) not null,
    password_hash varchar(100),
    locked_until timestamptz,
    created_at timestamptz not null default now(),
    unique (tenant_id, email)
);

create table project (
    id uuid primary key,
    tenant_id uuid not null references tenant(id),
    name varchar(128) not null,
    customer varchar(128) not null,
    clouds varchar(16)[] not null,
    start_date date not null,
    end_date date not null,
    status varchar(16) not null default 'active',      -- active | archived
    retention_days int not null default 180,
    archived_at timestamptz,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create table member (
    project_id uuid not null references project(id),
    tenant_id uuid not null,
    user_id uuid not null references app_user(id),
    role varchar(16) not null,                          -- ENGINEER | ARCHITECT | PM | CUSTOMER
    primary key (project_id, user_id)
);

create table node (
    id uuid primary key,
    tenant_id uuid not null,
    mode varchar(16) not null,                          -- collect | migrate
    name varchar(64) not null,
    version varchar(32),
    cert_expires_at timestamptz,
    last_seen timestamptz
);

create table application (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    name varchar(128) not null,
    criticality varchar(8),                             -- 核心 | 重要 | 一般
    saas_replace boolean not null default false,
    unique (project_id, name)
);

create table collect_task (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    node_id uuid references node(id),
    name varchar(128) not null,
    method varchar(16) not null,
    targets jsonb not null,
    options jsonb not null default '{}',
    status varchar(16) not null,
    percent int not null default 0,
    created_by uuid not null,
    created_at timestamptz not null default now()
);

create table host (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    ip inet,
    hostname varchar(255),
    os_name varchar(64),
    os_version varchar(64),
    vcpu int,
    mem_gb int,
    app_id uuid references application(id),
    sources varchar(16)[] not null default '{}',
    flags varchar(32)[] not null default '{}',
    strategy varchar(16),                               -- 冗余当前策略，加速列表
    field_sources jsonb not null default '{}',
    updated_at timestamptz not null default now(),
    unique (project_id, ip)
);

create table host_snapshot (
    id uuid primary key,
    tenant_id uuid not null,
    host_id uuid not null references host(id),
    source varchar(16) not null,
    collected_at timestamptz not null,
    payload jsonb not null
);

create table metric_1m (
    tenant_id uuid not null,
    host_id uuid not null,
    metric varchar(16) not null,                        -- cpu | mem | disk_iops_r | disk_iops_w | disk_bps_r | disk_bps_w | disk_used | net_rx | net_tx
    ts timestamptz not null,
    avg double precision not null,
    max double precision not null
) partition by range (ts);

create table metric_stat (
    host_id uuid not null,
    tenant_id uuid not null,
    metric varchar(16) not null,
    window_days int not null,
    avg double precision,
    p95 double precision,
    peak double precision,
    primary key (host_id, metric)
);

create table connection (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null,
    src_host uuid not null,
    dst_ip inet not null,
    dst_port int not null,
    process varchar(128),
    first_seen timestamptz not null,
    last_seen timestamptz not null,
    count bigint not null,
    unique (project_id, src_host, dst_ip, dst_port)
);

create table assessment_auto (
    host_id uuid primary key,
    tenant_id uuid not null,
    rule_version varchar(16) not null,
    strategy varchar(16) not null,
    sizing jsonb,
    reasons jsonb not null,
    computed_at timestamptz not null default now()
);

create table assessment_override (
    id uuid primary key,
    tenant_id uuid not null,
    host_id uuid not null,
    field varchar(16) not null,                         -- strategy | sizing | app
    old_value text,
    new_value text not null,
    reason text not null,
    created_by uuid not null,
    created_at timestamptz not null default now()
);

create table assessment_version (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null,
    no int not null,
    frozen_by uuid not null,
    frozen_at timestamptz not null default now(),
    snapshot jsonb not null,
    unique (project_id, no)
);

create or replace function forbid_change() returns trigger language plpgsql as $$
begin
    raise exception 'assessment_version is immutable';
end $$;

create trigger assessment_version_immutable before update or delete on assessment_version
    for each row when (current_setting('cma.purge', true) is distinct from 'on') execute function forbid_change();

create table risk (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null,
    level varchar(8) not null,                          -- high | medium | low
    type varchar(32) not null,
    target_type varchar(16) not null,
    target_id uuid,
    status varchar(16) not null default 'open'          -- open | resolved | accepted
);

create table survey_answer (
    id uuid primary key,
    tenant_id uuid not null,
    application_id uuid not null references application(id),
    fields jsonb not null,
    filled_by varchar(128) not null,
    filled_at timestamptz not null default now()
);

create table survey_link (
    token varchar(64) primary key,
    tenant_id uuid not null,
    application_id uuid not null references application(id),
    expires_at timestamptz not null
);

create table migration_task (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    node_id uuid references node(id),
    type varchar(8) not null,                           -- db | obj | file
    name varchar(128) not null,
    source jsonb not null,
    target jsonb not null,
    options jsonb not null default '{}',
    stage varchar(16) not null,
    status varchar(16) not null,
    total_bytes bigint,
    done_bytes bigint not null default 0,
    lag_seconds int,
    created_by uuid not null,
    created_at timestamptz not null default now()
);

create table migration_diff (
    id uuid primary key,
    tenant_id uuid not null,
    task_id uuid not null references migration_task(id),
    path varchar(1024) not null,
    reason varchar(32) not null
);

create table ai_call_log (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid,
    user_id uuid not null,
    model varchar(64) not null,
    masked_summary text,
    tools jsonb,
    created_at timestamptz not null default now()
);

create table audit_log (
    id uuid not null,
    tenant_id uuid not null,
    actor varchar(128) not null,
    action varchar(64) not null,
    target varchar(255),
    detail jsonb,
    created_at timestamptz not null default now()
) partition by range (created_at);

-- 行级安全
do $$
declare t text;
begin
    foreach t in array array['project','member','node','application','collect_task','host','host_snapshot','metric_stat',
        'connection','assessment_auto','assessment_override','assessment_version','risk','survey_answer','migration_task',
        'migration_diff','ai_call_log']
    loop
        execute format('alter table %I enable row level security', t);
        execute format('create policy tenant_isolation on %I using (tenant_id = current_setting(''app.tenant_id'')::uuid)', t);
    end loop;
end $$;
