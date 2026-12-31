-- 云侧公网地址（EIP / 实例固定公网 IP）：仅由云 API 同步刷新，只读派生字段。
-- 用于跨网采集匹配（公网 IP 上报合并到私网 IP 主机）与资源清单展示；host.ip 仍以私网 IP 为主身份。
-- host 已在 V6 启用并强制行级安全，本次仅加列与索引，不改变租户隔离。

alter table host add column if not exists public_ips inet[] not null default '{}';

create index if not exists host_public_ips_idx on host using gin (public_ips);

comment on column host.public_ips is '云侧公网地址集合（EIP/固定公网 IP），仅云 API 同步整体刷新，只读；为空表示无公网地址';