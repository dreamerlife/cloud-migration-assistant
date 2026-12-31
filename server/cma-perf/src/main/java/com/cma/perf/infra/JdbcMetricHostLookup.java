package com.cma.perf.infra;

import com.cma.perf.domain.MetricHostLookup;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** 在指定租户与项目内按 host_ip 批量解析 host_id（严格隔离跨租户与未知主机） */
@Repository
public class JdbcMetricHostLookup implements MetricHostLookup {

    private final JdbcTemplate jdbc;

    public JdbcMetricHostLookup(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<String, UUID> resolveHostIdsByIp(UUID tenantId, UUID projectId, Collection<String> hostIps) {
        if (hostIps == null || hostIps.isEmpty()) {
            return Map.of();
        }
        // 保留上报原文供节点精确匹配。私网主地址优先，多个公网候选时拒绝猜测。
        String[] ips = hostIps.stream().distinct().toArray(String[]::new);
        Map<String, UUID> result = new HashMap<>(ips.length);
        jdbc.query(con -> {
            var ps = con.prepareStatement("""
                    with scoped as (
                        select id, ip, public_ips from host where tenant_id = ? and project_id = ?
                    )
                    select a.addr, (array_agg(h.id order by (h.ip = a.addr::inet) desc nulls last))[1]
                    from unnest(?::text[]) as a(addr)
                    join scoped h on h.ip = a.addr::inet or h.public_ips @> array[a.addr::inet]
                    group by a.addr
                    having count(*) = 1 or bool_or(h.ip = a.addr::inet)
                    """);
            ps.setObject(1, tenantId);
            ps.setObject(2, projectId);
            Array arr = con.createArrayOf("text", ips);
            ps.setArray(3, arr);
            return ps;
        }, rs -> {
            result.put(rs.getString(1), rs.getObject(2, UUID.class));
        });
        return result;
    }
}
