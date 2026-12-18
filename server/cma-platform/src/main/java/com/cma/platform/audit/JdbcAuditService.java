package com.cma.platform.audit;

import com.cma.common.Ids;
import com.cma.common.TenantContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * 审计日志写入实现（T1-06）。audit_log 不在租户插件拦截范围内，也不启用行级安全，
 * 因此写入与查询都显式带租户条件；写入失败只记录日志，不影响业务事务。
 */
@Service
public class JdbcAuditService implements AuditService {

    private static final Logger log = LoggerFactory.getLogger(JdbcAuditService.class);

    private static final String INSERT = """
            insert into audit_log (id, tenant_id, project_id, actor, action, target, detail, created_at)
            values (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public JdbcAuditService(JdbcTemplate jdbc, ObjectMapper objectMapper, Clock clock) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Override
    public void record(String action, String target, Map<String, Object> detail) {
        record(null, action, target, detail);
    }

    @Override
    public void record(UUID projectId, String action, String target, Map<String, Object> detail) {
        record(contextTenant(), contextActor(), projectId, action, target, detail);
    }

    @Override
    public void record(UUID tenantId, UUID actor, UUID projectId, String action, String target,
                       Map<String, Object> detail) {
        recordAt(tenantId, actor, projectId, action, target, detail, clock.instant());
    }

    @Override
    public void recordAt(UUID tenantId, UUID actor, UUID projectId, String action, String target,
                         Map<String, Object> detail, Instant at) {
        if (tenantId == null || actor == null) {
            log.debug("audit skipped without tenant or actor: action={}", action);
            return;
        }
        try {
            jdbc.update(INSERT, Ids.uuidv7(), tenantId, projectId, actor.toString(), action, target,
                    toJson(detail), Timestamp.from(at == null ? clock.instant() : at));
        } catch (RuntimeException e) {
            log.warn("audit write failed: action={}, target={}", action, target, e);
        }
    }

    private static UUID contextTenant() {
        String tenantId = TenantContext.tenantId();
        return tenantId == null || tenantId.isBlank() ? null : UUID.fromString(tenantId);
    }

    private static UUID contextActor() {
        String userId = TenantContext.userId();
        return userId == null || userId.isBlank() ? null : UUID.fromString(userId);
    }

    private String toJson(Map<String, Object> detail) {
        if (detail == null || detail.isEmpty()) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(detail);
        } catch (JsonProcessingException e) {
            log.warn("audit detail not serializable: {}", detail.keySet(), e);
            return null;
        }
    }
}
