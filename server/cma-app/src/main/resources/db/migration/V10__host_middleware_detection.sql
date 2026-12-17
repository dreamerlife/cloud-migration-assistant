-- 中间件与数据库识别（T2-09，D-10，PRD 3.2.5）：基于 host_snapshot 识别 10 类中间件/数据库并推断主机角色。
-- host 已启用并强制行级安全，本次新增 roles 列；host_middleware 为新增业务表，启用并强制行级安全。

alter table host add column roles varchar(16)[] not null default '{}';

comment on column host.roles is '主机角色（database/cache/file/web/app，按顺序，T2-09 推断）';

create table host_middleware (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    host_id uuid not null references host(id),
    type varchar(32) not null,
    version varchar(64),
    instance_key varchar(255) not null default '',
    evidence jsonb not null default '{}'::jsonb,
    detected_at timestamptz not null default now(),
    unique (host_id, type, instance_key)
);

create index host_middleware_host_idx on host_middleware (tenant_id, project_id, host_id);
create index host_middleware_type_idx on host_middleware (tenant_id, project_id, type);

alter table host_middleware enable row level security;
create policy tenant_isolation on host_middleware using
    (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
alter table host_middleware force row level security;

comment on table host_middleware is '主机识别出的中间件与数据库实例（类型、版本、依据，T2-09）';
comment on column host_middleware.type is 'nginx/apache/tomcat/iis/mysql/postgresql/redis/oracle/sql_server/mongodb';
comment on column host_middleware.instance_key is '实例标识（pid:<pid> 或 进程名+参数），同主机同类型可多实例';
comment on column host_middleware.evidence is '识别依据：processName/pid/args/ports/versionSource/versionPackage/path';
