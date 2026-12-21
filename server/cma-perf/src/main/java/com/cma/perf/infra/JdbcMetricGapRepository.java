package com.cma.perf.infra;

import com.cma.perf.domain.MetricGap;
import com.cma.perf.domain.MetricGapRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * metric_gap JDBC 实现（T3-14）。
 * metric_1m 无 RLS，查询显式过滤 tenant_id；metric_gap 启用 FORCE RLS，须在 TenantContext 内调用。
 */
@Repository
public class JdbcMetricGapRepository implements MetricGapRepository {

    private static final String DISTINCT_TS_SQL = """
            select distinct ts
            from metric_1m
            where tenant_id = ? and host_id = ? and ts >= ? and ts <= ?
            order by ts
            """;

    private static final String DELETE_OVERLAP_SQL = """
            delete from metric_gap
            where tenant_id = ? and project_id = ? and host_id = ?
              and end_ts >= ? and start_ts <= ?
            """;

    private static final String UPSERT_GAP_SQL = """
            insert into metric_gap (id, tenant_id, project_id, host_id, start_ts, end_ts, updated_at)
            values (?, ?, ?, ?, ?, ?, now())
            on conflict (tenant_id, host_id, start_ts) do update set
                end_ts = excluded.end_ts,
                updated_at = now()
            """;

    private static final String FIND_BY_HOST_SQL = """
            select id, tenant_id, project_id, host_id, start_ts, end_ts
            from metric_gap
            where tenant_id = ? and project_id = ? and host_id = ?
              and end_ts >= ? and start_ts <= ?
            order by start_ts
            """;

    private final JdbcTemplate jdbc;

    public JdbcMetricGapRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Instant> findDistinctTimestamps(UUID tenantId, UUID hostId, Instant from, Instant to) {
        return jdbc.query(DISTINCT_TS_SQL, (rs, rowNum) -> rs.getTimestamp(1).toInstant(),
                tenantId, hostId, Timestamp.from(from), Timestamp.from(to));
    }

    @Override
    public void replaceGaps(UUID tenantId, UUID projectId, UUID hostId, Instant from, Instant to, List<MetricGap> gaps) {
        jdbc.update(DELETE_OVERLAP_SQL, tenantId, projectId, hostId, Timestamp.from(from), Timestamp.from(to));
        for (MetricGap g : gaps) {
            jdbc.update(UPSERT_GAP_SQL, g.id(), g.tenantId(), g.projectId(), g.hostId(),
                    Timestamp.from(g.startTs()), Timestamp.from(g.endTs()));
        }
    }

    @Override
    public List<MetricGap> findByHost(UUID tenantId, UUID projectId, UUID hostId, Instant from, Instant to) {
        return jdbc.query(FIND_BY_HOST_SQL, (rs, rowNum) -> new MetricGap(
                rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class),
                rs.getTimestamp(5).toInstant(),
                rs.getTimestamp(6).toInstant()),
                tenantId, projectId, hostId, Timestamp.from(from), Timestamp.from(to));
    }
}
