package com.cma.perf.infra;

import com.cma.perf.domain.MetricStat;
import com.cma.perf.domain.MetricStatRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 基于 PostgreSQL percentile_cont(0.95) 的 metric_stat 计算与查询实现（T3-13）。
 * metric_1m 无 RLS，所有查询显式过滤 m.tenant_id；
 * metric_stat / host 启用 FORCE RLS，调用方须已建立对应租户 TenantContext。
 */
@Repository
public class JdbcMetricStatRepository implements MetricStatRepository {

    private static final String RECOMPUTE_PROJECT_SQL = """
            insert into metric_stat (host_id, tenant_id, metric, window_days, avg, p95, peak)
            select m.host_id,
                   m.tenant_id,
                   m.metric,
                   ?,
                   avg(m.avg),
                   percentile_cont(0.95) within group (order by m.avg),
                   max(m.max)
            from metric_1m m
            join host h on h.id = m.host_id and h.tenant_id = m.tenant_id
            where m.tenant_id = ?
              and h.project_id = ?
              and m.ts >= ?
              and m.ts <= ?
            group by m.tenant_id, m.host_id, m.metric
            on conflict (host_id, metric) do update set
                window_days = excluded.window_days,
                avg = excluded.avg,
                p95 = excluded.p95,
                peak = excluded.peak
            """;

    private static final String RECOMPUTE_HOST_SQL = """
            insert into metric_stat (host_id, tenant_id, metric, window_days, avg, p95, peak)
            select m.host_id,
                   m.tenant_id,
                   m.metric,
                   ?,
                   avg(m.avg),
                   percentile_cont(0.95) within group (order by m.avg),
                   max(m.max)
            from metric_1m m
            where m.tenant_id = ?
              and m.host_id = ?
              and m.ts >= ?
              and m.ts <= ?
            group by m.tenant_id, m.host_id, m.metric
            on conflict (host_id, metric) do update set
                window_days = excluded.window_days,
                avg = excluded.avg,
                p95 = excluded.p95,
                peak = excluded.peak
            """;

    private static final String FIND_BY_HOST_SQL = """
            select tenant_id, host_id, metric, window_days, avg, p95, peak
            from metric_stat
            where tenant_id = ? and host_id = ?
            order by metric
            """;

    private static final String FIND_BY_PROJECT_SQL = """
            select s.tenant_id, s.host_id, s.metric, s.window_days, s.avg, s.p95, s.peak
            from metric_stat s
            join host h on h.id = s.host_id and h.tenant_id = s.tenant_id
            where s.tenant_id = ? and h.project_id = ?
            order by s.host_id, s.metric
            """;

    private final JdbcTemplate jdbc;

    public JdbcMetricStatRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public int recomputeForProject(UUID tenantId, UUID projectId, int windowDays, Instant now) {
        Instant from = now.minus(Duration.ofDays(windowDays));
        return jdbc.update(RECOMPUTE_PROJECT_SQL,
                windowDays, tenantId, projectId, Timestamp.from(from), Timestamp.from(now));
    }

    @Override
    public int recomputeForHost(UUID tenantId, UUID hostId, int windowDays, Instant now) {
        Instant from = now.minus(Duration.ofDays(windowDays));
        return jdbc.update(RECOMPUTE_HOST_SQL,
                windowDays, tenantId, hostId, Timestamp.from(from), Timestamp.from(now));
    }

    @Override
    public List<MetricStat> findByHost(UUID tenantId, UUID hostId) {
        return jdbc.query(FIND_BY_HOST_SQL, (rs, rowNum) -> new MetricStat(
                rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class),
                rs.getString(3),
                rs.getInt(4),
                rs.getDouble(5),
                rs.getDouble(6),
                rs.getDouble(7)), tenantId, hostId);
    }

    @Override
    public Map<UUID, List<MetricStat>> findByProject(UUID tenantId, UUID projectId) {
        Map<UUID, List<MetricStat>> out = new LinkedHashMap<>();
        jdbc.query(FIND_BY_PROJECT_SQL, rs -> {
            MetricStat stat = new MetricStat(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, UUID.class),
                    rs.getString(3),
                    rs.getInt(4),
                    rs.getDouble(5),
                    rs.getDouble(6),
                    rs.getDouble(7));
            out.computeIfAbsent(stat.hostId(), k -> new ArrayList<>()).add(stat);
        }, tenantId, projectId);
        return out;
    }
}
