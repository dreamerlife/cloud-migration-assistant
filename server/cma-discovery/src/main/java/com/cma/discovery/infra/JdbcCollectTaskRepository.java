package com.cma.discovery.infra;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CollectTaskRepository;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.SamplingSkip;
import com.cma.discovery.domain.SamplingSummary;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * 采集任务仓储（T2-07）。collect_task 表启用并强制行级安全，
 * 所有语句显式带 tenant_id，由数据库策略与应用条件双重隔离。
 */
@Repository
public class JdbcCollectTaskRepository implements CollectTaskRepository {

    /** 列表、详情、SSE 共用一个查询。无采样意图时不读取作业明细。 */
    private static final String SELECT_TASKS = """
            select t.id, t.tenant_id, t.project_id, t.node_id, t.name, t.method, t.targets, t.options,
                   t.status, t.percent, t.failures, t.created_by, t.retry_of, t.created_at, t.updated_at,
                   t.started_at, t.finished_at, jsonb_array_length(t.sampling_skips) as skipped, s.*
            from collect_task t
            left join lateral (
                select min(started_at) as sampling_start, max(expires_at) as sampling_end,
                       count(*) filter (where status = 'pending') as pending,
                       count(*) filter (where status = 'running') as running,
                       count(*) filter (where status = 'degraded') as degraded,
                       count(*) filter (where status = 'stopping') as stopping,
                       count(*) filter (where status = 'completed') as completed,
                       count(*) filter (where status = 'stopped') as stopped,
                       count(*) filter (where status = 'failed') as failed
                from perf_sampling
                where tenant_id = t.tenant_id and project_id = t.project_id and task_id = t.id
                  and t.options->>'samplingEnabled' = 'true'
            ) s on true
            where t.tenant_id = ? and t.project_id = ?
            """;

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
    private static final TypeReference<List<CollectTaskFailure>> FAILURE_LIST = new TypeReference<>() {};
    private static final TypeReference<List<SamplingSkip>> SKIP_LIST = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final CredentialRepository credentials;

    public JdbcCollectTaskRepository(JdbcTemplate jdbc, ObjectMapper mapper, CredentialRepository credentials) {
        this.credentials = credentials;
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** 统一覆盖 SSH、WinRM、Agent 安装/回退及云同步入口。按相同顺序锁定去重后的凭据。 */
    private CollectTaskOptions bindCredentials(CollectTask task) {
        CollectTaskOptions options = task.options();
        if (task.terminal()) {
            return options;
        }
        var aliases = new TreeSet<String>();
        aliases.add(options.credentialAlias());
        options.jumpHosts().forEach(jump -> aliases.add(jump.credentialAlias()));
        var versions = new TreeMap<String, String>();
        for (String alias : aliases) {
            credentials.lockAlias(task.tenantId(), task.projectId(), alias);
            CredentialMetadata credential = credentials.find(task.tenantId(), task.projectId(), alias)
                    .orElseThrow(() -> new BizException(ErrorCode.CONFLICT, "凭据已变更"));
            credential.requireReady();
            String expected = options.credentialVersions().get(alias);
            if (!credential.nodeId().equals(task.nodeId())
                    || (expected != null && !expected.equals(credential.version()))) {
                throw new BizException(ErrorCode.CONFLICT, "凭据已变更");
            }
            if (credential.autoDelete() && (options.samplingEnabled()
                    || credentials.inUse(task.tenantId(), task.projectId(), alias))) {
                throw new BizException(ErrorCode.CONFLICT, "自动删除凭据无法用于本次采集");
            }
            versions.put(alias, credential.version());
        }
        return new CollectTaskOptions(options.credentialAlias(), options.jumpHosts(), options.items(),
                options.perfDays(), options.concurrency(), options.samplingEnabled(), versions);
    }

    @Override
    @Transactional
    public void insert(CollectTask task) {
        jdbc.update("insert into collect_task (id, tenant_id, project_id, node_id, name, method, targets, options,"
                        + " status, percent, failures, created_by, retry_of, created_at, updated_at, started_at,"
                        + " finished_at) values (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?)",
                task.id(), task.tenantId(), task.projectId(), task.nodeId(), task.name(), task.method(),
                toJson(task.targets()), toJson(bindCredentials(task)), task.status().value(), task.percent(),
                toJson(task.failures()), task.createdBy(), task.retryOf(), timestamp(task.createdAt()),
                timestamp(task.updatedAt()), timestamp(task.startedAt()), timestamp(task.finishedAt()));
    }

    @Override
    public Optional<CollectTask> find(UUID tenantId, UUID projectId, UUID taskId) {
        List<CollectTask> rows = jdbc.query(SELECT_TASKS + " and t.id = ?",
                mapper(), tenantId, projectId, taskId);
        return rows.stream().findFirst();
    }

    @Override
    public List<CollectTask> findPage(UUID tenantId, UUID projectId, long offset, int limit) {
        return jdbc.query(SELECT_TASKS
                        + " order by created_at desc, id desc limit ? offset ?",
                mapper(), tenantId, projectId, limit, offset);
    }

    @Override
    public long count(UUID tenantId, UUID projectId) {
        Long total = jdbc.queryForObject("select count(*) from collect_task where tenant_id = ? and project_id = ?",
                Long.class, tenantId, projectId);
        return total == null ? 0 : total;
    }

    @Override
    public List<CollectTask> findRecent(UUID tenantId, UUID projectId, int limit) {
        return jdbc.query(SELECT_TASKS
                        + " order by created_at desc, id desc limit ?",
                mapper(), tenantId, projectId, limit);
    }

    @Override
    public List<CollectTask> findByIds(UUID tenantId, UUID projectId, Collection<UUID> taskIds) {
        if (taskIds == null || taskIds.isEmpty()) {
            return List.of();
        }
        String marks = String.join(",", Collections.nCopies(taskIds.size(), "?"));
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        params.add(projectId);
        params.addAll(taskIds);
        return jdbc.query(SELECT_TASKS + " and t.id in (" + marks + ")", mapper(), params.toArray());
    }

    @Override
    public boolean updateRuntime(CollectTask task) {
        return jdbc.update("update collect_task set status = ?, percent = ?, failures = ?::jsonb, updated_at = ?,"
                        + " started_at = ?, finished_at = ? where tenant_id = ? and project_id = ? and id = ?"
                        + " and status in ('pending', 'running')",
                task.status().value(), task.percent(), toJson(task.failures()), timestamp(task.updatedAt()),
                timestamp(task.startedAt()), timestamp(task.finishedAt()), task.tenantId(), task.projectId(),
                task.id()) == 1;
    }

    @Override
    @Transactional
    public boolean delete(UUID tenantId, UUID projectId, UUID taskId) {
        Long activeSampling = jdbc.queryForObject("select count(*) from perf_sampling"
                        + " where tenant_id = ? and project_id = ? and task_id = ?"
                        + " and status in ('pending', 'running', 'degraded', 'stopping')", Long.class,
                tenantId, projectId, taskId);
        if (activeSampling != null && activeSampling > 0) {
            throw new BizException(ErrorCode.CONFLICT, "任务性能采样尚未结束，请先停止采样");
        }
        // perf_sampling 外键不级联，已结束的采样作业随任务清理；perf_sampling_binding 由外键级联删除。
        jdbc.update("delete from perf_sampling where tenant_id = ? and project_id = ? and task_id = ?",
                tenantId, projectId, taskId);
        // 重试任务通过 retry_of 引用原任务，先解除引用并保留重试任务本身。
        jdbc.update("update collect_task set retry_of = null where tenant_id = ? and project_id = ? and retry_of = ?",
                tenantId, projectId, taskId);
        return jdbc.update("delete from collect_task where tenant_id = ? and project_id = ? and id = ?",
                tenantId, projectId, taskId) > 0;
    }

    @Override
    public List<SamplingSkip> findSamplingSkips(UUID tenantId, UUID projectId, UUID taskId) {
        List<String> rows = jdbc.queryForList("select sampling_skips::text from collect_task"
                + " where tenant_id = ? and project_id = ? and id = ?", String.class, tenantId, projectId, taskId);
        if (rows.isEmpty()) {
            return List.of();
        }
        return readList(rows.get(0), SKIP_LIST);
    }

    @Override
    public void appendSamplingSkips(UUID tenantId, UUID projectId, UUID taskId, List<SamplingSkip> skips) {
        if (skips == null || skips.isEmpty()) {
            return;
        }
        String json;
        try {
            json = mapper.writeValueAsString(skips);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize sampling skips", e);
        }
        jdbc.update("""
                update collect_task
                set sampling_skips = (
                    select coalesce(jsonb_agg(distinct elem), '[]'::jsonb)
                    from jsonb_array_elements(sampling_skips || ?::jsonb) elem
                )
                where tenant_id = ? and project_id = ? and id = ?
                """, json, tenantId, projectId, taskId);
    }

    private RowMapper<CollectTask> mapper() {
        return (rs, rowNum) -> mapRow(rs);
    }

    private CollectTask mapRow(ResultSet rs) throws SQLException {
        CollectTaskOptions options = readOptions(rs.getString("options"));
        return new CollectTask(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getObject("node_id", UUID.class),
                rs.getString("name"),
                rs.getString("method"),
                readList(rs.getString("targets"), STRING_LIST),
                options,
                CollectTaskStatus.parse(rs.getString("status")),
                rs.getInt("percent"),
                readList(rs.getString("failures"), FAILURE_LIST),
                rs.getObject("created_by", UUID.class),
                rs.getObject("retry_of", UUID.class),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("updated_at")),
                instant(rs.getTimestamp("started_at")),
                instant(rs.getTimestamp("finished_at")),
                options.samplingEnabled() ? new SamplingSummary(true, options.perfDays(),
                        instant(rs.getTimestamp("sampling_start")), instant(rs.getTimestamp("sampling_end")),
                        rs.getInt("pending"), rs.getInt("running"), rs.getInt("degraded"), rs.getInt("stopping"),
                        rs.getInt("completed"), rs.getInt("stopped"), rs.getInt("failed"), rs.getInt("skipped"))
                        : SamplingSummary.empty(options));
    }

    private String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value == null ? List.of() : value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize collect task json", e);
        }
    }

    private <T> List<T> readList(String json, TypeReference<List<T>> type) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<T> value = mapper.readValue(json, type);
            return value == null ? List.of() : value;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to parse collect task json", e);
        }
    }

    private CollectTaskOptions readOptions(String json) {
        if (json == null || json.isBlank()) {
            return new CollectTaskOptions("", List.of(), List.of(), CollectTaskOptions.DEFAULT_PERF_DAYS,
                    CollectTaskOptions.DEFAULT_CONCURRENCY);
        }
        try {
            return mapper.readValue(json, CollectTaskOptions.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to parse collect task options", e);
        }
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
