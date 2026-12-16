-- 启用 FORCE ROW LEVEL SECURITY（任务 #14）：应用账号即表属主，默认绕过行级安全，
-- 强制后属主的读写同样受 tenant_isolation 策略约束，由数据库层兜底多租户隔离。
--
-- 前置：所有访问这些表的路径都必须先建立租户上下文（TenantContext → app.tenant_id）。
-- 节点握手发生在租户上下文建立之前，因此新增不启用行级安全的 node_directory，
-- 与 node_registration_token、invitation 同理：只保存 node_id → tenant_id 的映射。

create table node_directory (
    node_id uuid primary key,
    tenant_id uuid not null,
    created_at timestamptz not null default now()
);

create index node_directory_tenant_idx on node_directory (tenant_id);

comment on table node_directory is '节点目录：握手时按 node_id 解析租户；不启用行级安全，只含节点与租户标识';

-- 回填必须在 force 之前执行：此时属主仍可读取 node 全表
insert into node_directory (node_id, tenant_id)
select id, tenant_id from node on conflict (node_id) do nothing;

-- 策略改用 missing_ok + nullif：未设置 app.tenant_id 的会话（如 DBA 直接查询）看到 0 行而不是报错。
-- 同时对这些表启用 FORCE，表属主也必须遵守策略（超级用户与 BYPASSRLS 角色仍然绕过）。
do $$
declare t text;
begin
    foreach t in array array['project','member','node','application','collect_task','host','host_snapshot','metric_stat',
        'connection','assessment_auto','assessment_override','assessment_version','risk','survey_answer','migration_task',
        'migration_diff','ai_call_log','node_upload']
    loop
        execute format('drop policy if exists tenant_isolation on %I', t);
        execute format('create policy tenant_isolation on %I using'
            || ' (tenant_id = nullif(current_setting(''app.tenant_id'', true), '''')::uuid)', t);
        execute format('alter table %I force row level security', t);
    end loop;
end $$;
