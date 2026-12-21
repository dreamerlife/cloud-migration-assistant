-- 权限不足补全字段（T3-08，D-07）：
-- 区分「Linux 只读权限不足」与「Agent 无 eBPF 回退（T3-03）」两种导致「依赖不完整」的原因，
-- 仅当所有原因均已解决（sudo 授权重采成功，或部署具备完整能力的 Agent）时才移除 host.flags 中的「依赖不完整」。
alter table host add column if not exists permission_incomplete boolean not null default false;
alter table host add column if not exists permission_gap_reason varchar(255);

comment on column host.permission_incomplete is 'Linux 只读账号无法读取其他用户进程与连接对应关系（D-07）';
comment on column host.permission_gap_reason is '权限不足原因摘要（如 network_process/process_cmdline）';
