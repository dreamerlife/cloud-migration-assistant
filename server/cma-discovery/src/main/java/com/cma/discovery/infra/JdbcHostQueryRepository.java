package com.cma.discovery.infra;

import com.cma.discovery.domain.HostDetail;
import com.cma.discovery.domain.HostFilter;
import com.cma.discovery.domain.HostFilterOptions;
import com.cma.discovery.domain.HostPowerStatus;
import com.cma.discovery.domain.HostQueryRepository;
import com.cma.discovery.domain.HostSummary;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 资源清单查询仓储（T2-11）。host / host_middleware / application 均启用并强制行级安全，
 * 所有语句显式带 tenant_id 与 project_id；列表分页默认按更新时间倒序，筛选项按项目聚合。
 */
@Repository
public class JdbcHostQueryRepository implements HostQueryRepository {

    // 先取最新云快照再判定状态，避免旧状态命中筛选或被其他来源的快照遮盖。
    private static final String LATEST_CLOUD = " left join lateral ("
            + "select nullif(lower(btrim(s.payload->'cloud'->>'status')), '') as raw_status, s.collected_at"
            + " from host_snapshot s where s.tenant_id = h.tenant_id and s.host_id = h.id and s.source = 'cloud_api'"
            + " order by s.collected_at desc, s.id desc limit 1) cloud on true";
    private static final List<String> KNOWN_CLOUD_VALUES = Arrays.stream(HostPowerStatus.values())
            .flatMap(status -> status.cloudValues().stream()).toList();
    private static final String SUMMARY_SELECT = "select h.id, h.project_id, host(h.ip) as ip, h.hostname,"
            + " h.os_name, h.os_version, h.vcpu, h.mem_gb, h.app_id, a.name as app_name, h.sources, h.flags,"
            + " h.roles, h.field_sources::text as field_sources, h.updated_at,"
            + " h.agent_status, h.agent_last_seen_at, h.agent_control_at, cloud.raw_status, cloud.collected_at as power_status_at,"
            + " (select array_agg(host(pub)) from unnest(h.public_ips) pub) as public_ips"
            + " from host h left join application a on a.id = h.app_id and a.tenant_id = h.tenant_id"
            + LATEST_CLOUD;
    private static final String COUNT_SELECT = "select count(*) from host h";
    private static final TypeReference<Map<String, String>> STRING_MAP = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> OBJECT_MAP = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcHostQueryRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public List<HostSummary> findPage(UUID tenantId, UUID projectId, HostFilter filter, long offset, int limit) {
        SqlParts parts = filterWhere(tenantId, projectId, filter);
        String sql = SUMMARY_SELECT + parts.where() + " order by h.updated_at desc, h.id desc limit ? offset ?";
        List<Object> params = new ArrayList<>(parts.params());
        params.add(limit);
        params.add(offset);
        return jdbc.query(sql, (rs, rowNum) -> mapSummary(rs), params.toArray());
    }

    @Override
    public long count(UUID tenantId, UUID projectId, HostFilter filter) {
        SqlParts parts = filterWhere(tenantId, projectId, filter);
        String join = filter != null && filter.powerStatus() != null ? LATEST_CLOUD : "";
        Long total = jdbc.queryForObject(COUNT_SELECT + join + parts.where(), Long.class, parts.params().toArray());
        return total == null ? 0 : total;
    }

    @Override
    public Optional<HostDetail> findDetail(UUID tenantId, UUID projectId, UUID hostId) {
        List<HostSummary> rows = jdbc.query(SUMMARY_SELECT
                        + " where h.tenant_id = ? and h.project_id = ? and h.id = ?",
                (rs, rowNum) -> mapSummary(rs), tenantId, projectId, hostId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        List<HostDetail.MiddlewareEntry> middleware = jdbc.query(
                "select type, version, instance_key, evidence::text as evidence from host_middleware"
                        + " where tenant_id = ? and project_id = ? and host_id = ? order by type, instance_key",
                (rs, rowNum) -> new HostDetail.MiddlewareEntry(rs.getString("type"), rs.getString("version"),
                        rs.getString("instance_key"), parseObjectMap(rs.getString("evidence"))),
                tenantId, projectId, hostId);
        return Optional.of(new HostDetail(rows.get(0), middleware, List.of(), List.of(), List.of(), List.of()));
    }

    @Override
    public HostFilterOptions findFilterOptions(UUID tenantId, UUID projectId) {
        List<HostFilterOptions.Application> applications = jdbc.query(
                "select id, name from application where tenant_id = ? and project_id = ? order by name, id limit 500",
                (rs, rowNum) -> new HostFilterOptions.Application(rs.getObject("id", UUID.class),
                        rs.getString("name")),
                tenantId, projectId);
        List<String> sources = jdbc.query(
                "select distinct s from host h, unnest(h.sources) s"
                        + " where h.tenant_id = ? and h.project_id = ? order by s",
                (rs, rowNum) -> rs.getString(1), tenantId, projectId);
        List<String> tags = jdbc.query(
                "select distinct f from host h, unnest(h.flags) f"
                        + " where h.tenant_id = ? and h.project_id = ? order by f",
                (rs, rowNum) -> rs.getString(1), tenantId, projectId);
        return new HostFilterOptions(applications, sources, tags);
    }

    @Override
    public Map<UUID, String> findNames(UUID tenantId, UUID projectId, Collection<UUID> hostIds) {
        Map<UUID, String> names = new LinkedHashMap<>();
        if (hostIds == null || hostIds.isEmpty()) {
            return names;
        }
        String marks = String.join(",", Collections.nCopies(hostIds.size(), "?"));
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        params.add(projectId);
        params.addAll(hostIds);
        jdbc.query("select id, hostname, host(ip) as ip from host"
                        + " where tenant_id = ? and project_id = ? and id in (" + marks + ")",
                (rs, rowNum) -> {
                    String hostname = rs.getString("hostname");
                    String ip = rs.getString("ip");
                    String label = hostname != null && !hostname.isBlank() ? hostname : ip;
                    if (label != null && !label.isBlank()) {
                        names.put(rs.getObject("id", UUID.class), label);
                    }
                    return null;
                }, params.toArray());
        return names;
    }

    private SqlParts filterWhere(UUID tenantId, UUID projectId, HostFilter filter) {
        StringBuilder where = new StringBuilder(" where h.tenant_id = ? and h.project_id = ?");
        List<Object> params = new ArrayList<>();
        params.add(tenantId);
        params.add(projectId);
        if (filter != null) {
            if (filter.keyword() != null) {
                String pattern = likePattern(filter.keyword());
                where.append(" and (h.hostname ilike ? escape '\\' or host(h.ip) ilike ? escape '\\'")
                        .append(" or h.os_name ilike ? escape '\\')");
                params.add(pattern);
                params.add(pattern);
                params.add(pattern);
            }
            if (filter.source() != null) {
                where.append(" and ? = any(h.sources)");
                params.add(filter.source().code());
            }
            if (filter.appId() != null) {
                where.append(" and h.app_id = ?");
                params.add(filter.appId());
            }
            if (filter.tag() != null) {
                where.append(" and ? = any(h.flags)");
                params.add(filter.tag());
            }
            HostPowerStatus power = filter.powerStatus();
            if (power == HostPowerStatus.NONE) {
                where.append(" and cloud.raw_status is null");
            } else if (power != null) {
                boolean unknown = power == HostPowerStatus.UNKNOWN;
                List<String> values = unknown ? KNOWN_CLOUD_VALUES : power.cloudValues();
                where.append(unknown ? " and cloud.raw_status not in (" : " and cloud.raw_status in (")
                        .append(String.join(",", Collections.nCopies(values.size(), "?"))).append(")");
                params.addAll(values);
            }
            if (HostFilter.NO_AGENT.equals(filter.agentStatus())) {
                where.append(" and h.agent_status is null");
            } else if (filter.agentStatus() != null) {
                where.append(" and h.agent_status = ?");
                params.add(filter.agentStatus());
            }
        }
        return new SqlParts(where.toString(), params);
    }

    private HostSummary mapSummary(ResultSet rs) throws SQLException {
        return new HostSummary(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getString("ip"),
                rs.getString("hostname"),
                rs.getString("os_name"),
                rs.getString("os_version"),
                (Integer) rs.getObject("vcpu"),
                (Integer) rs.getObject("mem_gb"),
                rs.getObject("app_id", UUID.class),
                rs.getString("app_name"),
                readStringArray(rs, "sources"),
                readStringArray(rs, "flags"),
                readStringArray(rs, "roles"),
                parseStringMap(rs.getString("field_sources")),
                instant(rs.getTimestamp("updated_at")),
                rs.getString("agent_status"),
                instant(rs.getTimestamp("agent_last_seen_at")),
                instant(rs.getTimestamp("agent_control_at")),
                HostPowerStatus.fromCloud(rs.getString("raw_status")),
                instant(rs.getTimestamp("power_status_at")),
                readStringArray(rs, "public_ips"));
    }

    private static List<String> readStringArray(ResultSet rs, String column) throws SQLException {
        List<String> values = new ArrayList<>();
        Array array = rs.getArray(column);
        if (array == null) {
            return values;
        }
        try {
            Object[] items = (Object[]) array.getArray();
            for (Object item : items) {
                if (item != null) {
                    values.add(item.toString());
                }
            }
        } finally {
            array.free();
        }
        return values;
    }

    private Map<String, String> parseStringMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, String> parsed = mapper.readValue(json, STRING_MAP);
            return parsed == null ? Map.of() : parsed;
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }

    private Map<String, Object> parseObjectMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = mapper.readValue(json, OBJECT_MAP);
            return parsed == null ? Map.of() : parsed;
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }

    private static String likePattern(String keyword) {
        String escaped = keyword.trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    private record SqlParts(String where, List<Object> params) {
    }
}
