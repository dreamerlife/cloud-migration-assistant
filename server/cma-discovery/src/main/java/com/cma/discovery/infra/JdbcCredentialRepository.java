package com.cma.discovery.infra;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.CredentialType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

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
            + " auto_delete, created_at, updated_at, credential_version, vault_versioned, cleanup_status";

    private static final RowMapper<CredentialMetadata> MAPPER = (rs, rowNum) -> new CredentialMetadata(
            rs.getObject("tenant_id", UUID.class),
            rs.getObject("project_id", UUID.class),
            rs.getString("alias"),
            CredentialType.parse(rs.getString("credential_type")),
            rs.getObject("node_id", UUID.class),
            rs.getBoolean("auto_delete"),
            instant(rs.getTimestamp("created_at")),
            instant(rs.getTimestamp("updated_at")), rs.getString("credential_version"),
            rs.getBoolean("vault_versioned"), rs.getString("cleanup_status"));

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
        jdbc.update("insert into credential (" + COLUMNS + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
                        + " on conflict (project_id, alias) do update set credential_type = excluded.credential_type,"
                        + " node_id = excluded.node_id, auto_delete = excluded.auto_delete,"
                        + " updated_at = excluded.updated_at, credential_version = excluded.credential_version"
                        + ", vault_versioned = excluded.vault_versioned where credential.tenant_id = excluded.tenant_id",
                metadata.tenantId(), metadata.projectId(), metadata.alias(), metadata.type().value(),
                metadata.nodeId(), metadata.autoDelete(), timestamp(metadata.createdAt()),
                timestamp(metadata.updatedAt()), metadata.version(), metadata.vaultVersioned(), metadata.cleanupStatus());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockAlias(UUID tenantId, UUID projectId, String alias) {
        jdbc.query("select pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> { },
                tenantId + "/" + projectId + "/" + alias);
    }

    @Override
    public boolean inUse(UUID tenantId, UUID projectId, String alias) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (
                    select 1 from collect_task t
                    where t.tenant_id = ? and t.project_id = ?
                      and (t.status in ('pending', 'running') or exists (
                          select 1 from perf_sampling s
                          where s.tenant_id = t.tenant_id and s.project_id = t.project_id and s.task_id = t.id
                            and s.status in ('pending', 'running', 'degraded', 'stopping')))
                      and (t.options->>'credentialAlias' = ? or
                           t.options->'jumpHosts' @> jsonb_build_array(jsonb_build_object('credentialAlias', ?::text))))
                """, Boolean.class, tenantId, projectId, alias, alias));
    }

    @Override
    @Transactional
    public void beginDelete(CredentialMetadata credential) {
        UUID tenantId = credential.tenantId();
        UUID projectId = credential.projectId();
        String alias = credential.alias();
        lockAlias(tenantId, projectId, alias);
        if (inUse(tenantId, projectId, alias)) {
            throw new BizException(ErrorCode.CONFLICT, "凭据使用中");
        }
        int claimed = jdbc.update("""
                update credential set cleanup_status = 'deleting', updated_at = now()
                where tenant_id = ? and project_id = ? and alias = ? and credential_version = ?
                  and cleanup_status in ('ready', 'failed')
                """, tenantId, projectId, alias, credential.version());
        if (claimed != 1) {
            throw new BizException(ErrorCode.CONFLICT, "凭据已变更或正在清理");
        }
    }

    @Override
    public boolean delete(CredentialMetadata credential) {
        return jdbc.update("delete from credential where tenant_id = ? and project_id = ? and alias = ?"
                        + " and credential_version = ? and cleanup_status = 'deleting'",
                credential.tenantId(), credential.projectId(), credential.alias(), credential.version()) == 1;
    }

    @Override
    public void failDelete(CredentialMetadata credential) {
        jdbc.update("update credential set cleanup_status = 'failed', updated_at = now()"
                        + " where tenant_id = ? and project_id = ? and alias = ?"
                        + " and credential_version = ? and cleanup_status = 'deleting'",
                credential.tenantId(), credential.projectId(), credential.alias(), credential.version());
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
