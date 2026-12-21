-- 云 API 同步资源与缺失项表（T3-04，D-02、ADR-13）：
-- 存放阿里云/华为云/腾讯云/天翼云同步的磁盘、VPC、子网、安全组、SLB、EIP、对象存储桶等非主机资源，
-- 以及 ADR-13 缺失项与补齐来源（host_collect / customer_import）。两张表均启用并强制行级安全。

create table cloud_resource (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    provider varchar(16) not null,
    region varchar(64) not null,
    resource_kind varchar(32) not null,     -- disk | vpc | subnet | security_group | load_balancer | eip | bucket
    resource_id varchar(255) not null,
    name varchar(255),
    payload jsonb not null default '{}',
    synced_at timestamptz not null default now(),
    unique (project_id, provider, region, resource_kind, resource_id)
);

create index cloud_resource_project_idx
    on cloud_resource (tenant_id, project_id, provider, resource_kind);

alter table cloud_resource enable row level security;
alter table cloud_resource force row level security;
create policy tenant_isolation on cloud_resource using
    (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

create table cloud_sync_supplement (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    provider varchar(16) not null,
    region varchar(64) not null,
    item varchar(128) not null,
    reason varchar(512),
    fallback varchar(32) not null,          -- host_collect | customer_import | monitor_api | none
    updated_at timestamptz not null default now(),
    unique (project_id, provider, region, item)
);

create index cloud_sync_supplement_project_idx
    on cloud_sync_supplement (tenant_id, project_id, provider);

alter table cloud_sync_supplement enable row level security;
alter table cloud_sync_supplement force row level security;
create policy tenant_isolation on cloud_sync_supplement using
    (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

comment on table cloud_resource is '云 API 同步资源记录（T3-04~T3-07）';
comment on table cloud_sync_supplement is '云 API 同步缺失项与补齐来源（ADR-13）';
