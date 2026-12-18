-- 主机多来源合并（T2-08，D-04）：同项目按 IP 合并，IP 为空按主机名匹配；字段来源记录在 host.field_sources。
-- host / host_snapshot 已在 V6 启用并强制行级安全，本次仅补索引与列注释，不改变租户隔离。

create index host_project_hostname_idx on host (tenant_id, project_id, lower(hostname))
    where hostname is not null;

create unique index host_project_hostname_noip_uniq on host (tenant_id, project_id, lower(hostname))
    where ip is null and hostname is not null;

create index host_snapshot_host_collected_idx on host_snapshot (tenant_id, host_id, collected_at desc);

comment on column host.sources is '来源枚举（agent/ssh/winrm/cloud_api/import）按优先级排序（T2-08）';
comment on column host.field_sources is '逐字段取值来源 {field: source}（T2-08）';
comment on table host_snapshot is '每个来源的原始采集结果（T2-08 合并依据）';
