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
        String[] ips = hostIps.toArray(String[]::new);
        Map<String, UUID> result = new HashMap<>(ips.length);
        jdbc.query(con -> {
            var ps = con.prepareStatement("""
                    select host(ip), id
                    from host
                    where tenant_id = ? and project_id = ? and ip = any (?::inet[])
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
