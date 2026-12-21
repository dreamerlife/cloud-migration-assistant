-- T3-01/T3-03 Agent 连接上报字段：协议与进程启动参数（PRD D-03）。
-- 唯一键加入 protocol，避免同项目同源主机访问同目标端口的 TCP 与 UDP 连接互相覆盖。

alter table connection add column if not exists protocol varchar(16) not null default 'tcp';
alter table connection add column if not exists process_args jsonb not null default '[]'::jsonb;

alter table connection drop constraint if exists connection_project_id_src_host_dst_ip_dst_port_key;
create unique index if not exists ux_connection_project_src_dst_port_protocol
    on connection (project_id, src_host, dst_ip, dst_port, protocol);

comment on column connection.protocol is '连接协议：tcp / udp（Agent 采集，T3-01）';
comment on column connection.process_args is '进程启动参数 JSON 数组（Agent 采集，T3-01）';
