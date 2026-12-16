package com.cma.nodegateway.infra;

import com.cma.nodegateway.domain.NodeRegistrationToken;
import com.cma.nodegateway.domain.NodeRegistrationTokenRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 注册令牌仓储（T1-08）：表不启用行级安全，令牌摘要全库唯一。 */
@Repository
public class JdbcNodeRegistrationTokenRepository implements NodeRegistrationTokenRepository {

    private static final String COLUMNS = "id, tenant_id, project_id, mode, expires_at, used_at, created_by,"
            + " created_at";

    private static final RowMapper<NodeRegistrationToken> MAPPER = (rs, rowNum) -> new NodeRegistrationToken(
            rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class),
            rs.getObject("project_id", UUID.class), rs.getString("mode"),
            rs.getTimestamp("expires_at").toInstant(), instant(rs.getTimestamp("used_at")),
            rs.getObject("created_by", UUID.class), rs.getTimestamp("created_at").toInstant());

    private final JdbcTemplate jdbc;

    public JdbcNodeRegistrationTokenRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    @Override
    public void insert(NodeRegistrationToken token, String tokenHash) {
        jdbc.update("insert into node_registration_token (" + COLUMNS + ", token_hash)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                token.id(), token.tenantId(), token.projectId(), token.mode(), Timestamp.from(token.expiresAt()),
                token.usedAt() == null ? null : Timestamp.from(token.usedAt()), token.createdBy(),
                Timestamp.from(token.createdAt()), tokenHash);
    }

    @Override
    public Optional<NodeRegistrationToken> findByTokenHash(String tokenHash) {
        List<NodeRegistrationToken> rows = jdbc.query(
                "select " + COLUMNS + " from node_registration_token where token_hash = ?", MAPPER, tokenHash);
        return rows.stream().findFirst();
    }

    @Override
    public boolean markUsed(String tokenHash, Instant usedAt) {
        return jdbc.update("update node_registration_token set used_at = ?"
                + " where token_hash = ? and used_at is null", Timestamp.from(usedAt), tokenHash) > 0;
    }
}
