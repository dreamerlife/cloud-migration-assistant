package com.cma.platform.audit;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.TenantContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 审计查询条件组装与 CSV 生成（SQL 执行由 AuditIT 覆盖） */
class AuditQueryServiceTest {

    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final UUID PROJECT_ID = UUID.randomUUID();
    private static final Instant FROM = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-16T00:00:00Z");

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void requiresTenantAndProjectOnly() {
        TenantContext.set(TENANT_ID.toString(), UUID.randomUUID().toString());
        List<Object> params = new ArrayList<>();

        String where = AuditQueryService.where(PROJECT_ID, null, null, null, params);

        assertEquals(" where tenant_id = ? and project_id = ?", where);
        assertEquals(List.of(TENANT_ID, PROJECT_ID), params);
    }

    @Test
    void appendsOptionalFiltersInPlaceholderOrder() {
        TenantContext.set(TENANT_ID.toString(), UUID.randomUUID().toString());
        List<Object> params = new ArrayList<>();

        String where = AuditQueryService.where(PROJECT_ID, "  PROJECT_CREATE  ", FROM, TO, params);

        assertEquals(" where tenant_id = ? and project_id = ? and action = ? and created_at >= ? and created_at < ?",
                where);
        assertEquals(List.of(TENANT_ID, PROJECT_ID, "PROJECT_CREATE", Timestamp.from(FROM), Timestamp.from(TO)),
                params);
    }

    @Test
    void ignoresBlankAction() {
        TenantContext.set(TENANT_ID.toString(), UUID.randomUUID().toString());
        List<Object> params = new ArrayList<>();

        String where = AuditQueryService.where(PROJECT_ID, "   ", null, null, params);

        assertEquals(" where tenant_id = ? and project_id = ?", where);
        assertEquals(2, params.size());
    }

    @Test
    void rejectsMissingTenant() {
        List<Object> params = new ArrayList<>();

        BizException e = assertThrows(BizException.class,
                () -> AuditQueryService.where(PROJECT_ID, null, null, null, params));

        assertEquals(ErrorCode.UNAUTHORIZED, e.errorCode());
        assertTrue(params.isEmpty());
    }

    @Test
    void rejectsMissingProject() {
        TenantContext.set(TENANT_ID.toString(), UUID.randomUUID().toString());
        List<Object> params = new ArrayList<>();

        BizException e = assertThrows(BizException.class,
                () -> AuditQueryService.where(null, null, null, null, params));

        assertEquals(ErrorCode.BAD_REQUEST, e.errorCode());
    }

    @Test
    void escapesCsvFields() {
        assertEquals("", AuditQueryService.escape(null));
        assertEquals("plain", AuditQueryService.escape("plain"));
        assertEquals("\"a,b\"", AuditQueryService.escape("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", AuditQueryService.escape("say \"hi\""));
        assertEquals("\"line1\nline2\"", AuditQueryService.escape("line1\nline2"));
        assertEquals("\"line1\r\nline2\"", AuditQueryService.escape("line1\r\nline2"));
    }

    @Test
    void buildsCsvWithBomAndHeaderUsingDisplayFields() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode detail = mapper.readTree("{\"customer\":\"客户\"}");
        List<AuditLogRecord> items = List.of(
                new AuditLogRecord(UUID.randomUUID(), PROJECT_ID, Instant.parse("2026-12-16T01:02:03Z"),
                        AuditActions.PROJECT_CREATE, "创建项目", "user-1", "张三", "项目,一", "项目,一", detail,
                        "客户：客户"),
                new AuditLogRecord(UUID.randomUUID(), PROJECT_ID, Instant.parse("2026-12-16T02:00:00Z"),
                        AuditActions.MEMBER_REMOVE, "移除成员", "user-2", "李四", null, "已移除成员", null, ""));

        String csv = AuditQueryService.toCsv(items);

        assertTrue(csv.startsWith("\uFEFF时间,操作人,动作,对象,详情\n"));
        assertTrue(csv.contains("2026-12-16T01:02:03Z,张三,创建项目,\"项目,一\",客户：客户\n"), csv);
        assertTrue(csv.contains("2026-12-16T02:00:00Z,李四,移除成员,已移除成员,\n"), csv);
        assertEquals(3, csv.split("\n").length, "表头 + 两条记录");
    }

    @Test
    void buildsCsvWithHeaderOnlyWhenEmpty() {
        assertEquals("\uFEFF时间,操作人,动作,对象,详情\n", AuditQueryService.toCsv(List.of()));
    }

    @Test
    void rendersEmptySummaryAsEmptyField() {
        AuditLogRecord record = new AuditLogRecord(UUID.randomUUID(), PROJECT_ID,
                Instant.parse("2026-12-16T00:00:00Z"), AuditActions.EXPORT, "导出", "user", "张三", "audit-logs",
                "审计日志", null, "");

        assertEquals("\uFEFF时间,操作人,动作,对象,详情\n2026-12-16T00:00:00Z,张三,导出,审计日志,\n",
                AuditQueryService.toCsv(List.of(record)));
    }
}