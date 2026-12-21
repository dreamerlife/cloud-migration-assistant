package com.cma.discovery.infra;

import com.cma.common.Ids;
import com.cma.discovery.domain.InventoryImportModels.ExistingHost;
import com.cma.discovery.domain.InventoryImportModels.ImportRecord;
import com.cma.discovery.domain.InventoryImportRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 资产清单导入与调整记录 JDBC 仓储（T3-09，D-09；表启用 FORCE RLS）。
 */
@Repository
public class JdbcInventoryImportRepository implements InventoryImportRepository {

    private final JdbcTemplate jdbc;

    public JdbcInventoryImportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insertImport(ImportRecord r) {
        jdbc.update(
                "insert into inventory_import (id, tenant_id, project_id, filename, status, total_rows,"
                        + " matched_count, uncollected_count, extra_count, conflict_count, diff_json,"
                        + " created_by, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)",
                r.id(), r.tenantId(), r.projectId(), r.filename(), r.status(), r.totalRows(),
                r.matchedCount(), r.uncollectedCount(), r.extraCount(), r.conflictCount(), r.diffJson(),
                r.createdBy(), Timestamp.from(r.createdAt()));
    }

    @Override
    public Optional<ImportRecord> findImport(UUID tenantId, UUID projectId, UUID importId) {
        List<ImportRecord> rows = jdbc.query(
                "select id, tenant_id, project_id, filename, status, total_rows,"
                        + " matched_count, uncollected_count, extra_count, conflict_count, diff_json::text,"
                        + " created_by, created_at, applied_at, applied_by"
                        + " from inventory_import where tenant_id = ? and project_id = ? and id = ?",
                (rs, i) -> {
                    Timestamp applied = rs.getTimestamp("applied_at");
                    return new ImportRecord(
                            rs.getObject("id", UUID.class),
                            rs.getObject("tenant_id", UUID.class),
                            rs.getObject("project_id", UUID.class),
                            rs.getString("filename"),
                            rs.getString("status"),
                            rs.getInt("total_rows"),
                            rs.getInt("matched_count"),
                            rs.getInt("uncollected_count"),
                            rs.getInt("extra_count"),
                            rs.getInt("conflict_count"),
                            rs.getString("diff_json"),
                            rs.getObject("created_by", UUID.class),
                            rs.getTimestamp("created_at").toInstant(),
                            applied == null ? null : applied.toInstant(),
                            rs.getObject("applied_by", UUID.class)
                    );
                },
                tenantId, projectId, importId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void markApplied(UUID tenantId, UUID projectId, UUID importId, UUID appliedBy) {
        jdbc.update(
                "update inventory_import set status = 'applied', applied_at = now(), applied_by = ?"
                        + " where tenant_id = ? and project_id = ? and id = ?",
                appliedBy, tenantId, projectId, importId);
    }

    @Override
    public List<ExistingHost> findProjectHosts(UUID tenantId, UUID projectId) {
        return jdbc.query(
                "select h.id, host(h.ip) as ip_text, h.hostname, a.name as app_name,"
                        + " h.sources, h.flags, h.field_sources::text as fs_text"
                        + " from host h left join application a on a.id = h.app_id"
                        + " where h.tenant_id = ? and h.project_id = ?",
                (rs, i) -> new ExistingHost(
                        rs.getObject("id", UUID.class),
                        rs.getString("ip_text"),
                        rs.getString("hostname"),
                        rs.getString("app_name"),
                        toList(rs.getArray("sources")),
                        toList(rs.getArray("flags")),
                        rs.getString("fs_text")
                ),
                tenantId, projectId);
    }

    @Override
    public UUID ensureApplication(UUID tenantId, UUID projectId, String appName) {
        String name = appName.trim();
        List<UUID> existing = jdbc.query(
                "select id from application where tenant_id = ? and project_id = ? and name = ?",
                (rs, i) -> rs.getObject("id", UUID.class),
                tenantId, projectId, name);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        UUID id = Ids.uuidv7();
        jdbc.update(
                "insert into application (id, tenant_id, project_id, name) values (?, ?, ?, ?)"
                        + " on conflict (project_id, name) do nothing",
                id, tenantId, projectId, name);
        return jdbc.queryForObject(
                "select id from application where tenant_id = ? and project_id = ? and name = ?",
                UUID.class, tenantId, projectId, name);
    }

    @Override
    public void addHostFlag(UUID tenantId, UUID projectId, UUID hostId, String flag) {
        jdbc.update(
                "update host set flags = case when ? = any(flags) then flags else array_append(flags, ?) end,"
                        + " updated_at = now() where tenant_id = ? and project_id = ? and id = ?",
                flag, flag, tenantId, projectId, hostId);
    }

    @Override
    public void updateHostApp(UUID tenantId, UUID projectId, UUID hostId, UUID appId, String source) {
        jdbc.update(
                "update host set app_id = ?,"
                        + " field_sources = jsonb_set(coalesce(field_sources, '{}'::jsonb), '{app_id}', to_jsonb(?::text), true),"
                        + " updated_at = now() where tenant_id = ? and project_id = ? and id = ?",
                appId, source, tenantId, projectId, hostId);
    }

    @Override
    public void updateHostHostname(UUID tenantId, UUID projectId, UUID hostId, String hostname, String source) {
        jdbc.update(
                "update host set hostname = ?,"
                        + " field_sources = jsonb_set(coalesce(field_sources, '{}'::jsonb), '{hostname}', to_jsonb(?::text), true),"
                        + " updated_at = now() where tenant_id = ? and project_id = ? and id = ?",
                hostname, source, tenantId, projectId, hostId);
    }

    @Override
    public void insertAdjustment(UUID tenantId, UUID projectId, UUID importId, UUID hostId,
                                 String fieldName, String collectedValue, String importValue,
                                 String chosenSource, UUID createdBy) {
        jdbc.update(
                "insert into inventory_adjustment (id, tenant_id, project_id, import_id, host_id,"
                        + " field_name, collected_value, import_value, chosen_source, created_by)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Ids.uuidv7(), tenantId, projectId, importId, hostId,
                fieldName, collectedValue, importValue, chosenSource, createdBy);
    }

    private static List<String> toList(Array arr) throws java.sql.SQLException {
        if (arr == null) {
            return List.of();
        }
        Object raw = arr.getArray();
        if (raw instanceof String[] ss) {
            return Arrays.asList(ss);
        }
        return List.of();
    }
}
