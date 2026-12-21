-- 资产清单导入暂存与冲突调整记录表（T3-09，D-09 / D-02）：
-- 启用并强制行级安全（FORCE ROW LEVEL SECURITY）。

create table inventory_import (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    filename varchar(255) not null,
    status varchar(32) not null default 'pending',
    total_rows int not null,
    matched_count int not null default 0,
    uncollected_count int not null default 0,
    extra_count int not null default 0,
    conflict_count int not null default 0,
    diff_json jsonb not null,
    created_by uuid not null,
    created_at timestamptz not null default now(),
    applied_at timestamptz,
    applied_by uuid
);

create index inventory_import_project_idx
    on inventory_import (tenant_id, project_id, created_at desc);

alter table inventory_import enable row level security;
alter table inventory_import force row level security;
create policy tenant_isolation on inventory_import using
    (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

create table inventory_adjustment (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    import_id uuid not null references inventory_import(id),
    host_id uuid references host(id),
    field_name varchar(64) not null,
    collected_value text,
    import_value text,
    chosen_source varchar(16) not null,
    created_by uuid not null,
    created_at timestamptz not null default now()
);

create index inventory_adjustment_import_idx
    on inventory_adjustment (tenant_id, project_id, import_id);

alter table inventory_adjustment enable row level security;
alter table inventory_adjustment force row level security;
create policy tenant_isolation on inventory_adjustment using
    (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

comment on table inventory_import is '资产清单导入暂存与四类比对结果（D-09）';
comment on table inventory_adjustment is '资产清单导入字段冲突解决与调整记录（D-09）';
