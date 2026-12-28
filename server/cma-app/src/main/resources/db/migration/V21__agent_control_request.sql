-- Agent 远程控制指令记录（B-04/D-03）：控制台生成指令标识与有效期（默认 120 秒），
-- 记录指令下发状态与 Agent 回传的执行结果，避免把指令下发成功视为执行成功。
create table agent_control_request (
    id uuid primary key,
    tenant_id uuid not null,
    project_id uuid not null references project(id),
    host_id uuid not null references host(id),
    host_ip varchar(255) not null,
    action varchar(16) not null check (action in ('stop', 'uninstall')),
    status varchar(16) not null default 'issued' check (status in ('issued', 'completed', 'failed')),
    error varchar(255),
    requested_by uuid not null,
    issued_at timestamptz not null,
    expires_at timestamptz not null,
    completed_at timestamptz,
    updated_at timestamptz not null default now()
);

create index agent_control_request_host_idx
    on agent_control_request (tenant_id, project_id, host_id, issued_at desc);

alter table agent_control_request enable row level security;
alter table agent_control_request force row level security;
create policy tenant_isolation on agent_control_request using
    (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    with check (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);

comment on table agent_control_request is 'Agent 远程控制指令（stop/uninstall）：绑定主机、有效期，记录执行结果';
comment on column agent_control_request.status is 'issued=已下发待确认，completed=Agent 确认执行成功，failed=Agent 回传执行失败；超过 expires_at 仍未确认按过期处理';