-- 节点 Agent 接入地址：节点在 Hello 中上报的 Agent 可达地址（host:port），供控制台一键安装命令预填。
alter table node add column if not exists agent_advertise_addr varchar(255);

comment on column node.agent_advertise_addr is 'Agent 接入地址 host:port，供一键安装命令预填；未上报为空';