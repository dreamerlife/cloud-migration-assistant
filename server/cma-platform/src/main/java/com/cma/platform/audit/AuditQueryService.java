package com.cma.platform.audit;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.common.TenantContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 审计日志查询与导出（T1-06，需求 D-11）：按项目查询、按项目导出 CSV。
 * audit_log 不启用行级安全，查询一律显式带租户条件；存储字段保持原样，展示字段由 {@link AuditLogPresenter} 投影。
 */
@Service
public class AuditQueryService {

    private static final Logger log = LoggerFactory.getLogger(AuditQueryService.class);

    private static final String SELECT_COLUMNS =
            "select id, project_id, actor, action, target, detail::text, created_at from audit_log";
    private static final String COUNT = "select count(*) from audit_log";
    private static final String CSV_HEADER = "时间,操作人,动作,对象,详情\n";

    private final JdbcTemplate jdbc;
    private final RowMapper<AuditLogEntry> rowMapper;
    private final AuditLogPresenter presenter;

    public AuditQueryService(JdbcTemplate jdbc, ObjectMapper objectMapper, AuditLogPresenter presenter) {
        this.jdbc = jdbc;
        this.presenter = presenter;
        this.rowMapper = (rs, rowNum) -> new AuditLogEntry(
                rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class), rs.getString("actor"),
                rs.getString("action"), rs.getString("target"), readDetail(objectMapper, rs.getString("detail")),
                rs.getTimestamp("created_at").toInstant());
    }

    /** 按项目分页查询，按时间倒序；action、起止时间可选 */
    public PageResult<AuditLogRecord> query(UUID projectId, String action, Instant from, Instant to, PageQuery page) {
        List<Object> params = new ArrayList<>();
        String where = where(projectId, action, from, to, params);
        UUID tenantId = contextTenant();
        long total = jdbc.queryForObject(COUNT + where, Long.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(page.size());
        pageParams.add(page.offset());
        List<AuditLogEntry> items = jdbc.query(SELECT_COLUMNS + where + " order by created_at desc, id desc limit ? offset ?",
                rowMapper, pageParams.toArray());
        return PageResult.of(presenter.present(tenantId, projectId, items), total, page);
    }

    /** 管理身份所在租户的非项目管理动作，不混入项目审计或登录事件。 */
    public PageResult<AuditLogRecord> management(String action, Instant from, Instant to, PageQuery page) {
        List<Object> params = new ArrayList<>();
        String where = tenantWhere(params) + " and project_id is null and action in (?, ?, ?, ?, ?, ?)";
        params.addAll(List.of(AuditActions.TENANT_CREATE, AuditActions.TENANT_ADMIN_ASSIGN,
                AuditActions.ACCOUNT_CREATE, AuditActions.ACTIVATION_RESEND,
                AuditActions.ACCOUNT_ACTIVATED, AuditActions.PLATFORM_ADMIN_BOOTSTRAP));
        String filtered = filtered(where, action, from, to, params);
        UUID tenantId = contextTenant();
        long total = jdbc.queryForObject(COUNT + filtered, Long.class, params.toArray());
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(page.size());
        pageParams.add(page.offset());
        List<AuditLogEntry> items = jdbc.query(SELECT_COLUMNS + filtered + " order by created_at desc, id desc limit ? offset ?",
                rowMapper, pageParams.toArray());
        return PageResult.of(presenter.present(tenantId, null, items), total, page);
    }

    /** 导出 CSV（UTF-8 带 BOM，便于 Excel 打开）；展示字段与页面一致 */
    public String exportCsv(UUID projectId, String action, Instant from, Instant to) {
        List<Object> params = new ArrayList<>();
        String where = where(projectId, action, from, to, params);
        UUID tenantId = contextTenant();
        List<AuditLogEntry> items = jdbc.query(SELECT_COLUMNS + where + " order by created_at desc",
                rowMapper, params.toArray());
        return toCsv(presenter.present(tenantId, projectId, items));
    }

    /**
     * 组装查询条件并按占位符顺序追加参数：租户与项目为必填条件，动作与起止时间可选。
     * 租户取自请求上下文，缺失视为未登录。
     */
    static String where(UUID projectId, String action, Instant from, Instant to, List<Object> params) {
        String base = tenantWhere(params);
        if (projectId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少项目标识");
        }
        params.add(projectId);
        return filtered(base + " and project_id = ?", action, from, to, params);
    }

    private static String tenantWhere(List<Object> params) {
        String tenantId = TenantContext.tenantId();
        if (tenantId == null || tenantId.isBlank()) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        params.add(UUID.fromString(tenantId));
        return " where tenant_id = ?";
    }

    private static UUID contextTenant() {
        return UUID.fromString(TenantContext.tenantId());
    }

    private static String filtered(String base, String action, Instant from, Instant to, List<Object> params) {
        StringBuilder where = new StringBuilder(base);
        if (action != null && !action.isBlank()) {
            where.append(" and action = ?");
            params.add(action.trim());
        }
        if (from != null) {
            where.append(" and created_at >= ?");
            params.add(Timestamp.from(from));
        }
        if (to != null) {
            where.append(" and created_at < ?");
            params.add(Timestamp.from(to));
        }
        return where.toString();
    }

    /** 生成 CSV 文本：UTF-8 BOM + 表头 + 按时间倒序的记录（展示字段与页面一致） */
    static String toCsv(List<AuditLogRecord> items) {
        StringBuilder csv = new StringBuilder("\uFEFF").append(CSV_HEADER);
        for (AuditLogRecord entry : items) {
            csv.append(escape(entry.createdAt().toString())).append(',')
                    .append(escape(entry.actorLabel())).append(',')
                    .append(escape(entry.actionLabel())).append(',')
                    .append(escape(entry.targetLabel())).append(',')
                    .append(escape(entry.detailSummary())).append('\n');
        }
        return csv.toString();
    }

    /** CSV 字段转义：含逗号、引号或换行时加引号，内部引号翻倍 */
    static String escape(String value) {
        if (value == null) {
            return "";
        }
        boolean needsQuotes = value.contains(",") || value.contains("\"") || value.contains("\n")
                || value.contains("\r");
        String escaped = value.replace("\"", "\"\"");
        return needsQuotes ? "\"" + escaped + "\"" : escaped;
    }

    private static JsonNode readDetail(ObjectMapper objectMapper, String detail) {
        if (detail == null || detail.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readTree(detail);
        } catch (JsonProcessingException e) {
            log.warn("audit detail is not valid json, kept as text: {}", detail, e);
            return objectMapper.getNodeFactory().textNode(detail);
        }
    }
}