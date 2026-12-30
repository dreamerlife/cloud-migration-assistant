-- 云 API 缺失项原因统一为产品级描述：回填存量记录，新同步会写入同样的文案。
-- cloud_sync_supplement 启用并强制行级安全，按租户设置会话上下文后更新，
-- 避免迁移连接非超级用户时静默跳过数据。

do $$
declare
    t uuid;
begin
    for t in select id from tenant loop
        perform set_config('app.tenant_id', t::text, true);

        update cloud_sync_supplement set reason = case
            when provider = 'aliyun' and item = '安全组规则明细' then '当前仅同步安全组清单，不含规则明细'
            when provider = 'aliyun' and item = 'ALB/NLB 负载均衡' then '当前仅同步传统型负载均衡，不含 ALB/NLB'
            when provider = 'huawei' and item = 'OBS 桶对象数/容量' then '对象数与容量由云平台后台统计，可能存在延迟；缺少统计权限时无数据'
            when provider = 'huawei' and item = '安全组规则明细' then '安全组规则随安全组清单返回，不含单独的规则明细'
            when provider = 'tencent' and item = '对象存储桶对象数、容量、存储类型' then '腾讯云对象存储不提供桶对象数、容量与存储类型的查询接口，需客户导入补齐'
            when provider = 'tencent' and item = '内存/磁盘使用率监控' then '依赖云监控组件上报，未安装时无数据'
            when provider = 'tencent' and item = '安全组规则明细' then '当前仅同步安全组清单，不含规则明细'
            when provider = 'ctyun' and item = '内存/磁盘使用率监控' then '依赖 UVP VMTools 或云监控 Agent 上报，未安装时无数据'
            when provider = 'ctyun' and item = '对象存储桶对象数、容量' then '当前仅能获取桶清单与存储类型，对象数与容量需客户导入补齐'
            when provider = 'ctyun' and item = '安全组规则明细' then '当前仅同步安全组清单，不含规则明细'
            else reason
        end
        where (provider, item) in (
            ('aliyun', '安全组规则明细'),
            ('aliyun', 'ALB/NLB 负载均衡'),
            ('huawei', 'OBS 桶对象数/容量'),
            ('huawei', '安全组规则明细'),
            ('tencent', '对象存储桶对象数、容量、存储类型'),
            ('tencent', '内存/磁盘使用率监控'),
            ('tencent', '安全组规则明细'),
            ('ctyun', '内存/磁盘使用率监控'),
            ('ctyun', '对象存储桶对象数、容量'),
            ('ctyun', '安全组规则明细')
        );
    end loop;
    perform set_config('app.tenant_id', '', true);
end $$;