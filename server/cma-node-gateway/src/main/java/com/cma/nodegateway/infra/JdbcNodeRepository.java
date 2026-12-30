package com.cma.nodegateway.infra;

import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 节点仓储（T1-08）。node 表启用行级安全但应用账号即属主，写入与查询都显式带租户条件。
 */
@Repository
public class JdbcNodeRepository implements NodeRepository {

    private static final String COLUMNS = "id, tenant_id, project_id, mode, name, version, cert_serial,"
            + " cert_expires_at, registered_at, last_seen, last_seq, revoked_at, agent_advertise_addr";

    private static final RowMapper<NodeRecord> MAPPER = (rs, rowNum) -> new NodeRecord(
            rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
            rs.getObject("project_id", UUID.class), rs.getString("mode"), rs.getString("name"),
            rs.getString("version"), rs.getString("cert_serial"),
            instant(rs.getTimestamp("cert_expires_at")), instant(rs.getTimestamp("registered_at")),
            instant(rs.getTimestamp("last_seen")), rs.getLong("last_seq"), instant(rs.getTimestamp("revoked_at")),
            rs.getString("agent_advertise_addr"));

    private final JdbcTemplate jdbc;

    public JdbcNodeRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    @Override
    public void insert(NodeRecord node) {
        jdbc.update("insert into node (" + COLUMNS + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                node.id(), node.tenantId(), node.projectId(), node.mode(), node.name(), node.version(),
                node.certSerial(), timestamp(node.certExpiresAt()), timestamp(node.registeredAt()),
                timestamp(node.lastSeen()), node.lastSeq(), timestamp(node.revokedAt()),
                node.agentAdvertiseAddr());
    }

    @Override
    public Optional<NodeRecord> findById(UUID nodeId) {
        List<NodeRecord> rows = jdbc.query("select " + COLUMNS + " from node where id = ?", MAPPER, nodeId);
        return rows.stream().findFirst();
    }

    @Override
    public List<NodeRecord> findByProject(UUID tenantId, UUID projectId) {
        return jdbc.query("select " + COLUMNS + " from node where tenant_id = ? and project_id = ?"
                + " order by registered_at desc nulls last", MAPPER, tenantId, projectId);
    }

    @Override
    public List<NodeRecord> findByIds(UUID tenantId, Collection<UUID> nodeIds) {
        if (nodeIds == null || nodeIds.isEmpty()) {
            return List.of();
        }
        String marks = String.join(",", Collections.nCopies(nodeIds.size(), "?"));
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        params.addAll(nodeIds);
        return jdbc.query("select " + COLUMNS + " from node where tenant_id = ? and id in (" + marks + ")",
                MAPPER, params.toArray());
    }

    @Override
    public void touch(UUID nodeId, UUID tenantId, Instant lastSeen, String version) {
        jdbc.update("update node set last_seen = ?, version = coalesce(?, version)"
                + " where id = ? and tenant_id = ?", timestamp(lastSeen), version, nodeId, tenantId);
    }

    @Override
    public void advanceSeq(UUID nodeId, UUID tenantId, long seq) {
        jdbc.update("update node set last_seq = ? where id = ? and tenant_id = ? and last_seq < ?",
                seq, nodeId, tenantId, seq);
    }

    @Override
    public void updateCertificate(UUID nodeId, UUID tenantId, String serial, Instant expiresAt) {
        jdbc.update("update node set cert_serial = ?, cert_expires_at = ? where id = ? and tenant_id = ?",
                serial, timestamp(expiresAt), nodeId, tenantId);
    }

    @Override
    public void updateAgentAdvertiseAddr(UUID nodeId, UUID tenantId, String address) {
        jdbc.update("update node set agent_advertise_addr = ? where id = ? and tenant_id = ?",
                address, nodeId, tenantId);
    }

    @Override
    public void revoke(UUID nodeId, UUID tenantId, Instant at) {
        jdbc.update("update node set revoked_at = ? where id = ? and tenant_id = ? and revoked_at is null",
                timestamp(at), nodeId, tenantId);
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
