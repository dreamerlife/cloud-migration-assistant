-- 主机当前 Agent 状态：与 host.sources 的历史来源解耦，单独记录 Agent 的安装/停止/卸载状态。
-- 现有主机中历史来源含 agent 的记录回填为 installed（与迁移前的控制入口行为一致）；
-- 仅由 SSH / 云 API / 导入发现的主机保持为空。
alter table host add column if not exists agent_status varchar(16);
alter table host add column if not exists agent_last_seen_at timestamptz;
alter table host add column if not exists agent_control_at timestamptz;

do $$
declare
    t uuid;
begin
    for t in select id from tenant loop
        perform set_config('app.tenant_id', t::text, true);
        update host set agent_status = 'installed'
            where agent_status is null and 'agent' = any(sources);
    end loop;
    perform set_config('app.tenant_id', '', true);
end $$;

alter table host drop constraint if exists host_agent_status_check;
alter table host add constraint host_agent_status_check
    check (agent_status is null or agent_status in ('installed', 'stopped', 'uninstalled'));

comment on column host.agent_status is '当前 Agent 状态：installed / stopped / uninstalled；未安装或仅无代理采集为空';
comment on column host.agent_last_seen_at is '最近一次收到 Agent 上报（source=agent）的时间';
comment on column host.agent_control_at is '最近一次 Agent 停止/卸载成功回执的时间';