-- 仅由 Agent 实际上报建立控制路由，存量主机等待下一次上报，不能从云侧地址推断。
alter table host
    add column agent_node_id uuid,
    add column agent_host_ip varchar(128),
    add column agent_reported_at timestamptz,
    add constraint host_agent_route_check check ((agent_node_id is null) = (agent_host_ip is null));

-- 旧指令没有唯一接收节点，保留历史记录，不推断归属。
alter table agent_control_request add column node_id uuid;

comment on column host.agent_node_id is '最近一次 Agent 主机上报所属采集节点';
comment on column host.agent_host_ip is 'Agent 实际上报标识，保留节点匹配所需的原始地址文本';
comment on column host.agent_reported_at is 'Agent 主机上报的采集时间，用于识别乱序补传';
comment on column agent_control_request.node_id is '指令下发时绑定的采集节点';
