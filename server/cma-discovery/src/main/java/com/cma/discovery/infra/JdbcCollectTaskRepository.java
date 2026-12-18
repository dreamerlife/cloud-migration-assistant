package com.cma.discovery.infra;

import com.cma.common.CollectTaskStatus;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CollectTaskRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 采集任务仓储（T2-07）。collect_task 表启用并强制行级安全，
 * 所有语句显式带 tenant_id，由数据库策略与应用条件双重隔离。
 */
@Repository
public class JdbcCollectTaskRepository implements CollectTaskRepository {

    private static final String COLUMNS = "id, tenant_id, project_id, node_id, name, method, targets, options,"
            + " status, percent, failures, created_by, retry_of, created_at, updated_at, started_at, finished_at";

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
    private static final TypeReference<List<CollectTaskFailure>> FAILURE_LIST = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcCollectTaskRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public void insert(CollectTask task) {
        jdbc.update("insert into collect_task (id, tenant_id, project_id, node_id, name, method, targets, options,"
                        + " status, percent, failures, created_by, retry_of, created_at, updated_at, started_at,"
                        + " finished_at) values (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?)",
                task.id(), task.tenantId(), task.projectId(), task.nodeId(), task.name(), task.method(),
                toJson(task.targets()), toJson(task.options()), task.status().value(), task.percent(),
                toJson(task.failures()), task.createdBy(), task.retryOf(), timestamp(task.createdAt()),
                timestamp(task.updatedAt()), timestamp(task.startedAt()), timestamp(task.finishedAt()));
    }

    @Override
    public Optional<CollectTask> find(UUID tenantId, UUID projectId, UUID taskId) {
        List<CollectTask> rows = jdbc.query("select " + COLUMNS + " from collect_task"
                        + " where tenant_id = ? and project_id = ? and id = ?",
                mapper(), tenantId, projectId, taskId);
        return rows.stream().findFirst();
    }

    @Override
    public List<CollectTask> findPage(UUID tenantId, UUID projectId, long offset, int limit) {
        return jdbc.query("select " + COLUMNS + " from collect_task where tenant_id = ? and project_id = ?"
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
        return jdbc.query("select " + COLUMNS + " from collect_task where tenant_id = ? and project_id = ?"
                        + " order by created_at desc, id desc limit ?",
                mapper(), tenantId, projectId, limit);
    }

    @Override
    public void updateRuntime(CollectTask task) {
        jdbc.update("update collect_task set status = ?, percent = ?, failures = ?::jsonb, updated_at = ?,"
                        + " started_at = ?, finished_at = ? where tenant_id = ? and project_id = ? and id = ?",
                task.status().value(), task.percent(), toJson(task.failures()), timestamp(task.updatedAt()),
                timestamp(task.startedAt()), timestamp(task.finishedAt()), task.tenantId(), task.projectId(),
                task.id());
    }

    @Override
    public boolean delete(UUID tenantId, UUID projectId, UUID taskId) {
        return jdbc.update("delete from collect_task where tenant_id = ? and project_id = ? and id = ?",
                tenantId, projectId, taskId) > 0;
    }

    private RowMapper<CollectTask> mapper() {
        return (rs, rowNum) -> mapRow(rs);
    }

    private CollectTask mapRow(ResultSet rs) throws SQLException {
        return new CollectTask(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getObject("node_id", UUID.class),
                rs.getString("name"),
                rs.getString("method"),
                readList(rs.getString("targets"), STRING_LIST),
                readOptions(rs.getString("options")),
                CollectTaskStatus.parse(rs.getString("status")),
                rs.getInt("percent"),
                readList(rs.getString("failures"), FAILURE_LIST),
                rs.getObject("created_by", UUID.class),
                rs.getObject("retry_of", UUID.class),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("updated_at")),
                instant(rs.getTimestamp("started_at")),
                instant(rs.getTimestamp("finished_at")));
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
