package com.cma.discovery.infra;

import com.cma.discovery.domain.AgentInstallToken;
import com.cma.discovery.domain.AgentInstallTokenRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Agent 安装令牌 JDBC 仓储实现（T3-02）。
 */
@Repository
public class JdbcAgentInstallTokenRepository implements AgentInstallTokenRepository {

    private static final String COLUMNS = "id, tenant_id, project_id, node_id, max_uses, used_count,"
            + " expires_at, created_by, created_at";

    private static final RowMapper<AgentInstallToken> MAPPER = (rs, rowNum) -> new AgentInstallToken(
            rs.getObject("id", UUID.class),
            rs.getObject("tenant_id", UUID.class),
            rs.getObject("project_id", UUID.class),
            rs.getObject("node_id", UUID.class),
            rs.getInt("max_uses"),
            rs.getInt("used_count"),
            rs.getTimestamp("expires_at").toInstant(),
            rs.getObject("created_by", UUID.class),
            rs.getTimestamp("created_at").toInstant());

    private final JdbcTemplate jdbc;

    public JdbcAgentInstallTokenRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(AgentInstallToken token, String tokenHash) {
        jdbc.update("insert into agent_install_token (" + COLUMNS + ", token_hash)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                token.id(), token.tenantId(), token.projectId(), token.nodeId(),
                token.maxUses(), token.usedCount(), Timestamp.from(token.expiresAt()),
                token.createdBy(), Timestamp.from(token.createdAt()), tokenHash);
    }

    @Override
    public Optional<AgentInstallToken> findByTokenHash(UUID tenantId, String tokenHash) {
        List<AgentInstallToken> rows = jdbc.query(
                "select " + COLUMNS + " from agent_install_token where tenant_id = ? and token_hash = ?",
                MAPPER, tenantId, tokenHash);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public boolean consumeOne(UUID tenantId, UUID tokenId, Instant now) {
        int updated = jdbc.update(
                "update agent_install_token set used_count = used_count + 1"
                        + " where tenant_id = ? and id = ? and used_count < max_uses and expires_at > ?",
                tenantId, tokenId, Timestamp.from(now));
        return updated == 1;
    }

    @Override
    public void delete(UUID tenantId, UUID projectId, UUID tokenId) {
        jdbc.update("delete from agent_install_token where tenant_id = ? and project_id = ? and id = ?",
                tenantId, projectId, tokenId);
    }
}
