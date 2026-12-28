-- 云 API 二次同步：按 cloud.instance_id 匹配已有主机并清理云上已不存在的实例。
-- 主机身份仍以 host_snapshot.payload 的 cloud.provider/region/instance_id 为准，不新增业务字段；
-- 仅增加部分表达式索引，加速按云实例身份匹配与按厂商/地域对账清理。

create index host_snapshot_cloud_identity_idx
    on host_snapshot (
        tenant_id,
        (payload->'cloud'->>'provider'),
        (payload->'cloud'->>'region'),
        (payload->'cloud'->>'instance_id')
    )
    where source = 'cloud_api';

comment on index host_snapshot_cloud_identity_idx is
    '云 API 主机按 provider/region/instance_id 匹配已有主机与清理陈旧实例（T3-04，D-02）';
