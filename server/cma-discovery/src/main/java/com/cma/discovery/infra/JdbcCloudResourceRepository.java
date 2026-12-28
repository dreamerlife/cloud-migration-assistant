package com.cma.discovery.infra;

import com.cma.discovery.domain.CloudResource;
import com.cma.discovery.domain.CloudResourceRepository;
import com.cma.discovery.domain.CloudSupplement;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 云资源与缺失项 JDBC 仓储实现（T3-04~T3-07）。
 */
@Repository
public class JdbcCloudResourceRepository implements CloudResourceRepository {

    private final JdbcTemplate jdbc;

    public JdbcCloudResourceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void upsertResource(CloudResource r) {
        jdbc.update(
                "insert into cloud_resource (id, tenant_id, project_id, provider, region, resource_kind,"
                        + " resource_id, name, payload, synced_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)"
                        + " on conflict (project_id, provider, region, resource_kind, resource_id)"
                        + " do update set name = excluded.name, payload = excluded.payload,"
                        + " synced_at = excluded.synced_at",
                r.id(), r.tenantId(), r.projectId(), r.provider(), r.region(), r.resourceKind(),
                r.resourceId(), r.name(), r.payloadJson() == null ? "{}" : r.payloadJson(),
                Timestamp.from(r.syncedAt()));
    }

    @Override
    public void upsertSupplement(CloudSupplement s) {
        jdbc.update(
                "insert into cloud_sync_supplement (id, tenant_id, project_id, provider, region, item,"
                        + " reason, fallback, updated_at)"
                        + " values (?, ?, ?, ?, ?, ?, ?, ?, ?)"
                        + " on conflict (project_id, provider, region, item)"
                        + " do update set reason = excluded.reason, fallback = excluded.fallback,"
                        + " updated_at = excluded.updated_at",
                s.id(), s.tenantId(), s.projectId(), s.provider(), s.region(), s.item(),
                s.reason(), s.fallback(), Timestamp.from(s.updatedAt()));
    }

    @Override
    public List<CloudResource> findResources(UUID tenantId, UUID projectId, String provider, String resourceKind) {
        StringBuilder sql = new StringBuilder(
                "select id, tenant_id, project_id, provider, region, resource_kind, resource_id,"
                        + " name, payload::text as payload_text, synced_at"
                        + " from cloud_resource where tenant_id = ? and project_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        if (provider != null && !provider.isBlank()) {
            sql.append(" and provider = ?");
            args.add(provider.trim().toLowerCase());
        }
        if (resourceKind != null && !resourceKind.isBlank()) {
            sql.append(" and resource_kind = ?");
            args.add(resourceKind.trim().toLowerCase());
        }
        sql.append(" order by synced_at desc, resource_kind asc, resource_id asc");
        return jdbc.query(sql.toString(), (rs, rowNum) -> new CloudResource(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getString("provider"),
                rs.getString("region"),
                rs.getString("resource_kind"),
                rs.getString("resource_id"),
                rs.getString("name"),
                rs.getString("payload_text"),
                rs.getTimestamp("synced_at").toInstant()), args.toArray());
    }

    @Override
    public int deleteStaleResources(UUID tenantId, UUID projectId, String provider, String region,
                                    String resourceKind, Set<String> keepResourceIds) {
        // 客户导入补齐的资源（payload.source=customer_import）不由云 API 同步结果接管清理
        String notImported = " and coalesce(payload->>'source', '') <> 'customer_import'";
        if (keepResourceIds == null || keepResourceIds.isEmpty()) {
            return jdbc.update("delete from cloud_resource where tenant_id = ? and project_id = ? and provider = ?"
                            + " and region = ? and resource_kind = ?" + notImported,
                    tenantId, projectId, provider, region, resourceKind);
        }
        return jdbc.update("delete from cloud_resource where tenant_id = ? and project_id = ? and provider = ?"
                        + " and region = ? and resource_kind = ? and not (resource_id = any(?::varchar[]))"
                        + notImported,
                tenantId, projectId, provider, region, resourceKind, arrayLiteral(keepResourceIds));
    }

    private static String arrayLiteral(Set<String> values) {
        StringBuilder builder = new StringBuilder("{");
        boolean first = true;
        for (String value : values) {
            if (!first) {
                builder.append(',');
            }
            first = false;
            builder.append('"')
                    .append(value.replace("\\", "\\\\").replace("\"", "\\\""))
                    .append('"');
        }
        return builder.append('}').toString();
    }

    @Override
    public List<CloudSupplement> findSupplements(UUID tenantId, UUID projectId, String provider) {
        StringBuilder sql = new StringBuilder(
                "select id, tenant_id, project_id, provider, region, item, reason, fallback, updated_at"
                        + " from cloud_sync_supplement where tenant_id = ? and project_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        if (provider != null && !provider.isBlank()) {
            sql.append(" and provider = ?");
            args.add(provider.trim().toLowerCase());
        }
        sql.append(" order by updated_at desc, item asc");
        return jdbc.query(sql.toString(), (rs, rowNum) -> new CloudSupplement(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getString("provider"),
                rs.getString("region"),
                rs.getString("item"),
                rs.getString("reason"),
                rs.getString("fallback"),
                rs.getTimestamp("updated_at").toInstant()), args.toArray());
    }
}
