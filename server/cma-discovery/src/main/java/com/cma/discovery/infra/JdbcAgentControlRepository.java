package com.cma.discovery.infra;

import com.cma.discovery.domain.AgentControlRecord;
import com.cma.discovery.domain.AgentControlRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Agent 远程控制指令 JDBC 仓储（B-04）。表启用 FORCE RLS，语句显式带 tenant_id 与 project_id。
 */
@Repository
public class JdbcAgentControlRepository implements AgentControlRepository {

    private static final String COLUMNS = "id, tenant_id, project_id, host_id, node_id, host_ip, action, status, error,"
            + " requested_by, issued_at, expires_at, completed_at";

    private static final RowMapper<AgentControlRecord> MAPPER = (rs, rowNum) -> new AgentControlRecord(
            rs.getObject("id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getObject("project_id", UUID.class),
            rs.getObject("host_id", UUID.class),
            rs.getObject("node_id", UUID.class),
            rs.getString("host_ip"),
            rs.getString("action"),
            rs.getString("status"),
            rs.getString("error"),
            rs.getObject("requested_by", UUID.class),
            rs.getTimestamp("issued_at").toInstant(),
            rs.getTimestamp("expires_at").toInstant(),
            rs.getTimestamp("completed_at") == null ? null : rs.getTimestamp("completed_at").toInstant());

    private final JdbcTemplate jdbc;

    public JdbcAgentControlRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(AgentControlRecord record) {
        jdbc.update("insert into agent_control_request (" + COLUMNS + ")"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                record.id(), record.tenantId(), record.projectId(), record.hostId(), record.nodeId(),
                record.hostIp(), record.action(), record.status(), record.error(), record.requestedBy(),
                Timestamp.from(record.issuedAt()), Timestamp.from(record.expiresAt()),
                record.completedAt() == null ? null : Timestamp.from(record.completedAt()));
    }

    @Override
    public Optional<AgentControlRecord> find(UUID tenantId, UUID projectId, UUID controlId) {
        List<AgentControlRecord> rows = jdbc.query(
                "select " + COLUMNS + " from agent_control_request"
                        + " where tenant_id = ? and project_id = ? and id = ?",
                MAPPER, tenantId, projectId, controlId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public int complete(UUID tenantId, UUID projectId, UUID controlId, UUID nodeId, String hostIp, boolean ok,
                        String error, Instant completedAt) {
        return jdbc.update("update agent_control_request set status = ?, error = ?, completed_at = ?, updated_at = ?"
                        + " where tenant_id = ? and project_id = ? and id = ?"
                        + " and node_id = ? and host_ip = ? and status = 'issued'",
                ok ? AgentControlRecord.STATUS_COMPLETED : AgentControlRecord.STATUS_FAILED,
                AgentControlRecord.truncate(error), Timestamp.from(completedAt), Timestamp.from(completedAt),
                tenantId, projectId, controlId, nodeId, hostIp);
    }
}