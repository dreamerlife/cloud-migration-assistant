package com.cma.discovery.infra;

import com.cma.common.Ids;
import com.cma.discovery.domain.HostDetectionRepository;
import com.cma.discovery.domain.HostRole;
import com.cma.discovery.domain.MiddlewareDetection;
import com.cma.discovery.domain.MiddlewareEvidence;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 主机中间件/数据库识别结果落库（T2-09）。host_middleware 启用并强制行级安全，
 * 所有语句显式带 tenant_id 与 project_id；识别前按来源优先级读取 host_snapshot。
 */
@Repository
public class JdbcHostDetectionRepository implements HostDetectionRepository {

    private static final int MAX_VERSION_LENGTH = 64;
    private static final int MAX_INSTANCE_KEY_LENGTH = 255;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public JdbcHostDetectionRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Override
    public boolean hostExists(UUID tenantId, UUID projectId, UUID hostId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from host where tenant_id = ? and project_id = ? and id = ?",
                Integer.class, tenantId, projectId, hostId);
        return count != null && count > 0;
    }

    @Override
    public List<String> findPayloadsByPriority(UUID tenantId, UUID projectId, UUID hostId) {
        return jdbc.query("select s.payload::text from host_snapshot s"
                        + " join host h on h.id = s.host_id and h.tenant_id = s.tenant_id"
                        + " where s.tenant_id = ? and h.project_id = ? and s.host_id = ?"
                        + " order by case s.source"
                        + " when 'agent' then 1 when 'ssh' then 2 when 'winrm' then 2"
                        + " when 'cloud_api' then 3 when 'import' then 4 else 5 end,"
                        + " s.collected_at desc, s.id desc",
                (rs, rowNum) -> rs.getString(1), tenantId, projectId, hostId);
    }

    @Override
    public void replace(UUID tenantId, UUID projectId, UUID hostId, List<HostRole> roles,
                        List<MiddlewareDetection> middleware, Instant detectedAt) {
        jdbc.update("delete from host_middleware where tenant_id = ? and project_id = ? and host_id = ?",
                tenantId, projectId, hostId);
        if (middleware != null) {
            for (MiddlewareDetection detection : middleware) {
                jdbc.update("insert into host_middleware (id, tenant_id, project_id, host_id, type, version,"
                                + " instance_key, evidence, detected_at) values (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)",
                        Ids.uuidv7(), tenantId, projectId, hostId, detection.type().code(),
                        truncate(detection.version(), MAX_VERSION_LENGTH),
                        truncate(detection.instanceKey() == null ? "" : detection.instanceKey(),
                                MAX_INSTANCE_KEY_LENGTH),
                        evidenceJson(detection.evidence()), Timestamp.from(detectedAt));
            }
        }
        jdbc.update("update host set roles = ?::varchar(16)[], updated_at = now()"
                        + " where tenant_id = ? and project_id = ? and id = ?",
                arrayLiteral(roles), tenantId, projectId, hostId);
    }

    private String evidenceJson(MiddlewareEvidence evidence) {
        if (evidence == null) {
            return "{}";
        }
        try {
            return mapper.writeValueAsString(evidence);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize middleware evidence", e);
        }
    }

    private static String arrayLiteral(List<HostRole> roles) {
        if (roles == null || roles.isEmpty()) {
            return "{}";
        }
        StringBuilder builder = new StringBuilder("{");
        for (int i = 0; i < roles.size(); i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(roles.get(i).code());
        }
        return builder.append('}').toString();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
