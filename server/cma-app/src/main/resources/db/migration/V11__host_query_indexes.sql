-- 资源清单查询（T2-11，D-04）：分页按项目与更新时间倒序、按应用/来源/标签筛选。
-- host 已在 V6 启用并强制行级安全，本次仅补索引，不改变租户隔离。

create index host_project_updated_idx on host (tenant_id, project_id, updated_at desc, id desc);
create index host_project_app_idx on host (tenant_id, project_id, app_id) where app_id is not null;
create index host_sources_gin_idx on host using gin (sources);
create index host_flags_gin_idx on host using gin (flags);
