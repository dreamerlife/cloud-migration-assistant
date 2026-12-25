package com.cma.discovery.infra;

import com.cma.discovery.domain.PerfSampling;
import com.cma.discovery.domain.PerfSamplingRepository;
import com.cma.discovery.domain.SamplingLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/** 逐主机采样作业仓储（A-04）；perf_sampling 启用并强制行级安全，所有语句显式带租户条件。 */
@Repository
public class JdbcPerfSamplingRepository implements PerfSamplingRepository {

    private static final String COLUMNS = "id, tenant_id, project_id, task_id, node_id, host_id, target, method,"
            + " status, desired_status, revision, started_at, expires_at, issued_at, authorized_until,"
            + " last_sampled_at, failure_count, failure_reason, stop_reason, updated_at";

    private static final RowMapper<PerfSampling> MAPPER = (rs, rowNum) -> mapRow(rs);

    private final JdbcTemplate jdbc;

    public JdbcPerfSamplingRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static PerfSampling mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        SamplingLifecycle.Status status = SamplingLifecycle.Status.valueOf(
                rs.getString("status").toUpperCase(Locale.ROOT));
        String stopText = rs.getString("stop_reason");
        SamplingLifecycle.StopReason stopReason = stopText == null ? null
                : SamplingLifecycle.StopReason.valueOf(stopText.toUpperCase(Locale.ROOT));
        SamplingLifecycle lifecycle = new SamplingLifecycle(status, rs.getLong("revision"),
                instant(rs.getTimestamp("started_at")), instant(rs.getTimestamp("expires_at")),
                instant(rs.getTimestamp("issued_at")), instant(rs.getTimestamp("authorized_until")), stopReason);
        return new PerfSampling(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
                rs.getObject("project_id", UUID.class), rs.getObject("task_id", UUID.class),
                rs.getObject("node_id", UUID.class), rs.getObject("host_id", UUID.class),
                rs.getString("target"), rs.getString("method"), lifecycle,
                instant(rs.getTimestamp("last_sampled_at")), rs.getInt("failure_count"),
                rs.getString("failure_reason"), instant(rs.getTimestamp("updated_at")));
    }

    @Override
    public void insert(PerfSampling sampling) {
        SamplingLifecycle lifecycle = sampling.lifecycle();
        jdbc.update("insert into perf_sampling (" + COLUMNS + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                        + " ?, ?, ?, ?, ?)",
                sampling.id(), sampling.tenantId(), sampling.projectId(), sampling.taskId(), sampling.nodeId(),
                sampling.hostId(), sampling.target(), sampling.method(), statusValue(lifecycle.status()),
                desiredStatus(lifecycle.status()), lifecycle.revision(), timestamp(lifecycle.startedAt()),
                timestamp(lifecycle.expiresAt()), timestamp(lifecycle.issuedAt()), timestamp(lifecycle.authorizedUntil()),
                timestamp(sampling.lastSampledAt()), sampling.failureCount(), sampling.failureReason(),
                stopReasonValue(lifecycle.stopReason()), timestamp(sampling.updatedAt()));
    }

    @Override
    public boolean update(PerfSampling sampling, long expectedRevision) {
        SamplingLifecycle lifecycle = sampling.lifecycle();
        return jdbc.update("update perf_sampling set status = ?, desired_status = ?, revision = ?, started_at = ?,"
                        + " expires_at = ?, issued_at = ?, authorized_until = ?, last_sampled_at = ?,"
                        + " failure_count = ?, failure_reason = ?, stop_reason = ?, updated_at = ?"
                        + " where tenant_id = ? and project_id = ? and id = ? and revision = ?",
                statusValue(lifecycle.status()), desiredStatus(lifecycle.status()), lifecycle.revision(),
                timestamp(lifecycle.startedAt()), timestamp(lifecycle.expiresAt()), timestamp(lifecycle.issuedAt()),
                timestamp(lifecycle.authorizedUntil()), timestamp(sampling.lastSampledAt()), sampling.failureCount(),
                sampling.failureReason(), stopReasonValue(lifecycle.stopReason()), timestamp(sampling.updatedAt()),
                sampling.tenantId(), sampling.projectId(), sampling.id(), expectedRevision) == 1;
    }

    @Override
    public Optional<PerfSampling> find(UUID tenantId, UUID projectId, UUID id) {
        return jdbc.query("select " + COLUMNS + " from perf_sampling where tenant_id = ? and project_id = ?"
                + " and id = ?", MAPPER, tenantId, projectId, id).stream().findFirst();
    }

    @Override
    public List<PerfSampling> findByTask(UUID tenantId, UUID projectId, UUID taskId) {
        return jdbc.query("select " + COLUMNS + " from perf_sampling where tenant_id = ? and project_id = ?"
                + " and task_id = ? order by target, id", MAPPER, tenantId, projectId, taskId);
    }

    @Override
    public List<PerfSampling> findPageByTask(UUID tenantId, UUID projectId, UUID taskId, long offset, int limit) {
        return jdbc.query("select " + COLUMNS + " from perf_sampling where tenant_id = ? and project_id = ?"
                        + " and task_id = ? order by target, id limit ? offset ?",
                MAPPER, tenantId, projectId, taskId, limit, offset);
    }

    @Override
    public long countByTask(UUID tenantId, UUID projectId, UUID taskId) {
        Long count = jdbc.queryForObject("select count(*) from perf_sampling where tenant_id = ? and project_id = ?"
                + " and task_id = ?", Long.class, tenantId, projectId, taskId);
        return count == null ? 0 : count;
    }

    @Override
    public Optional<PerfSampling> findActiveByHost(UUID tenantId, UUID projectId, UUID hostId) {
        return jdbc.query("select " + COLUMNS + " from perf_sampling where tenant_id = ? and project_id = ?"
                        + " and host_id = ? and status in ('pending', 'running', 'degraded', 'stopping')"
                        + " order by updated_at desc limit 1",
                MAPPER, tenantId, projectId, hostId).stream().findFirst();
    }

    @Override
    public Optional<PerfSampling> findLatestByHost(UUID tenantId, UUID projectId, UUID hostId) {
        return jdbc.query("select " + COLUMNS + " from perf_sampling where tenant_id = ? and project_id = ?"
                        + " and host_id = ? order by updated_at desc, id desc limit 1",
                MAPPER, tenantId, projectId, hostId).stream().findFirst();
    }

    @Override
    public List<PerfSampling> findAllActive(UUID tenantId) {
        return jdbc.query("select " + COLUMNS + " from perf_sampling where tenant_id = ?"
                        + " and status in ('pending', 'running', 'degraded', 'stopping')"
                        + " order by updated_at, id",
                MAPPER, tenantId);
    }

    @Override
    public int stopActiveForProject(UUID tenantId, UUID projectId, Instant now) {
        return jdbc.update("update perf_sampling set status = 'stopping', desired_status = 'stopped',"
                        + " stop_reason = 'project_archived', revision = revision + 1, updated_at = ?"
                        + " where tenant_id = ? and project_id = ?"
                        + " and status in ('pending', 'running', 'degraded')",
                timestamp(now), tenantId, projectId);
    }

    @Override
    public void saveBinding(UUID tenantId, UUID projectId, UUID taskId, String target, UUID hostId) {
        jdbc.update("insert into perf_sampling_binding (tenant_id, project_id, task_id, target, host_id)"
                        + " values (?, ?, ?, ?, ?)"
                        + " on conflict (tenant_id, task_id, target) do update set host_id = excluded.host_id,"
                        + " project_id = excluded.project_id",
                tenantId, projectId, taskId, target, hostId);
    }

    @Override
    public List<PerfSamplingBinding> findBindings(UUID tenantId, UUID projectId, UUID taskId) {
        return jdbc.query("select target, host_id from perf_sampling_binding"
                        + " where tenant_id = ? and project_id = ? and task_id = ? order by target",
                (rs, rowNum) -> new PerfSamplingBinding(rs.getString("target"),
                        rs.getObject("host_id", UUID.class)),
                tenantId, projectId, taskId);
    }

    @Override
    public boolean hostExists(UUID tenantId, UUID projectId, UUID hostId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select exists (select 1 from host"
                + " where tenant_id = ? and project_id = ? and id = ?)", Boolean.class, tenantId, projectId, hostId));
    }

    @Override
    public boolean hasRecentAgentMetric(UUID tenantId, UUID projectId, UUID hostId, Instant since) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (
                    select 1 from metric_1m m
                    join host h on h.id = m.host_id and h.tenant_id = m.tenant_id
                    where m.tenant_id = ? and h.project_id = ? and m.host_id = ?
                      and m.source = 'agent' and m.ts >= ?
                )
                """, Boolean.class, tenantId, projectId, hostId, timestamp(since)));
    }

    private static String statusValue(SamplingLifecycle.Status status) {
        return status.name().toLowerCase(Locale.ROOT);
    }

    private static String desiredStatus(SamplingLifecycle.Status status) {
        return switch (status) {
            case PENDING, RUNNING, DEGRADED -> "running";
            default -> "stopped";
        };
    }

    private static String stopReasonValue(SamplingLifecycle.StopReason reason) {
        return reason == null ? null : reason.name().toLowerCase(Locale.ROOT);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
