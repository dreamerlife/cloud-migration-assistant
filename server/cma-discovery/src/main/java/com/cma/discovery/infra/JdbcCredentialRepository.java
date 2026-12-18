package com.cma.discovery.infra;

import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.CredentialType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 凭据元数据仓储（T2-01）。credential 表启用并强制行级安全，
 * 所有语句显式带 tenant_id，由数据库策略与应用条件双重隔离。
 */
@Repository
public class JdbcCredentialRepository implements CredentialRepository {

    private static final String COLUMNS = "tenant_id, project_id, alias, credential_type, node_id,"
            + " auto_delete, created_at, updated_at";

    private static final RowMapper<CredentialMetadata> MAPPER = (rs, rowNum) -> new CredentialMetadata(
            rs.getObject("tenant_id", UUID.class),
            rs.getObject("project_id", UUID.class),
            rs.getString("alias"),
            CredentialType.parse(rs.getString("credential_type")),
            rs.getObject("node_id", UUID.class),
            rs.getBoolean("auto_delete"),
            instant(rs.getTimestamp("created_at")),
            instant(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbc;

    public JdbcCredentialRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<CredentialMetadata> findByProject(UUID tenantId, UUID projectId) {
        return jdbc.query("select " + COLUMNS + " from credential where tenant_id = ? and project_id = ?"
                + " order by alias", MAPPER, tenantId, projectId);
    }

    @Override
    public Optional<CredentialMetadata> find(UUID tenantId, UUID projectId, String alias) {
        List<CredentialMetadata> rows = jdbc.query("select " + COLUMNS + " from credential"
                + " where tenant_id = ? and project_id = ? and alias = ?", MAPPER, tenantId, projectId, alias);
        return rows.stream().findFirst();
    }

    @Override
    public void upsert(CredentialMetadata metadata) {
        jdbc.update("insert into credential (" + COLUMNS + ") values (?, ?, ?, ?, ?, ?, ?, ?)"
                        + " on conflict (project_id, alias) do update set credential_type = excluded.credential_type,"
                        + " node_id = excluded.node_id, auto_delete = excluded.auto_delete,"
                        + " updated_at = excluded.updated_at where credential.tenant_id = excluded.tenant_id",
                metadata.tenantId(), metadata.projectId(), metadata.alias(), metadata.type().value(),
                metadata.nodeId(), metadata.autoDelete(), timestamp(metadata.createdAt()),
                timestamp(metadata.updatedAt()));
    }

    @Override
    public boolean delete(UUID tenantId, UUID projectId, String alias) {
        return jdbc.update("delete from credential where tenant_id = ? and project_id = ? and alias = ?",
                tenantId, projectId, alias) > 0;
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
