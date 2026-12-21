package com.cma.perf.infra;

import com.cma.perf.domain.HostMetricsRepository;
import com.cma.perf.domain.MetricSeriesPoint;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 主机性能曲线查询仓储（T3-16）：metric_1m 无 RLS，查询显式过滤 tenant_id/host_id/ts/metric。 */
@Repository
public class JdbcHostMetricsRepository implements HostMetricsRepository {

    private final JdbcTemplate jdbc;

    public JdbcHostMetricsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean hostExists(UUID tenantId, UUID projectId, UUID hostId) {
        Boolean exists = jdbc.queryForObject(
                "select exists(select 1 from host where tenant_id = ? and project_id = ? and id = ?)",
                Boolean.class, tenantId, projectId, hostId);
        return Boolean.TRUE.equals(exists);
    }

    @Override
    public Map<String, List<MetricSeriesPoint>> findSeries(UUID tenantId, UUID hostId, List<String> metrics,
                                                           Instant from, Instant to) {
        if (metrics == null || metrics.isEmpty()) {
            return Map.of();
        }
        StringBuilder placeholders = new StringBuilder();
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(hostId);
        args.add(Timestamp.from(from));
        args.add(Timestamp.from(to));
        for (String metric : metrics) {
            if (placeholders.length() > 0) {
                placeholders.append(',');
            }
            placeholders.append('?');
            args.add(metric);
        }
        String sql = "select metric, ts, avg, max from metric_1m"
                + " where tenant_id = ? and host_id = ? and ts >= ? and ts <= ?"
                + " and metric in (" + placeholders + ") order by metric, ts";
        Map<String, List<MetricSeriesPoint>> out = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            String metric = rs.getString("metric");
            out.computeIfAbsent(metric, key -> new ArrayList<>())
                    .add(new MetricSeriesPoint(rs.getTimestamp("ts").toInstant(),
                            rs.getDouble("avg"), rs.getDouble("max")));
        }, args.toArray());
        return out;
    }
}
