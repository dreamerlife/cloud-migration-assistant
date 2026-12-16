package com.cma.project.domain;

import com.cma.common.BizException;
import com.cma.common.FieldViolation;
import com.cma.common.ProjectStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 项目领域规则：创建校验、编辑、归档与取消归档 */
class ProjectTest {

    private static final UUID ID = UUID.randomUUID();
    private static final UUID TENANT_ID = UUID.randomUUID();
    private static final LocalDate START = LocalDate.of(2026, 1, 1);
    private static final LocalDate END = LocalDate.of(2026, 6, 30);
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");

    private static Project create() {
        return Project.create(ID, TENANT_ID, " 迁移项目 ", " 客户A ", List.of(Cloud.ALIYUN, Cloud.CTYUN),
                START, END, NOW);
    }

    @Test
    void createsActiveProjectWithDefaults() {
        Project project = create();

        assertEquals("迁移项目", project.name(), "名称去除首尾空白");
        assertEquals("客户A", project.customer());
        assertEquals(List.of(Cloud.ALIYUN, Cloud.CTYUN), project.clouds());
        assertEquals(ProjectStatus.ACTIVE, project.status());
        assertEquals(180, project.retentionDays());
        assertNull(project.archivedAt());
        assertFalse(project.isArchived());
    }

    @Test
    void rejectsBlankName() {
        BizException e = assertThrows(BizException.class, () -> Project.create(ID, TENANT_ID, "  ", "客户",
                List.of(Cloud.ALIYUN), START, END, NOW));

        assertEquals(40001, e.code());
        assertTrue(violations(e).contains(new FieldViolation("name", "不能为空")));
    }

    @Test
    void rejectsTooLongName() {
        BizException e = assertThrows(BizException.class, () -> Project.create(ID, TENANT_ID, "x".repeat(129),
                "客户", List.of(Cloud.ALIYUN), START, END, NOW));

        assertTrue(violations(e).contains(new FieldViolation("name", "最大为 128")));
    }

    @Test
    void rejectsEmptyClouds() {
        BizException e = assertThrows(BizException.class, () -> Project.create(ID, TENANT_ID, "项目", "客户",
                List.of(), START, END, NOW));

        assertTrue(violations(e).contains(new FieldViolation("clouds", "至少选择一个目标云")));
    }

    @Test
    void rejectsEndDateBeforeStartDate() {
        BizException e = assertThrows(BizException.class, () -> Project.create(ID, TENANT_ID, "项目", "客户",
                List.of(Cloud.ALIYUN), END, START, NOW));

        assertTrue(violations(e).contains(new FieldViolation("endDate", "不能早于开始日期")));
    }

    @Test
    void rejectsMissingDates() {
        BizException e = assertThrows(BizException.class, () -> Project.create(ID, TENANT_ID, "项目", "客户",
                List.of(Cloud.ALIYUN), null, null, NOW));

        assertTrue(violations(e).contains(new FieldViolation("startDate", "不能为空")));
        assertTrue(violations(e).contains(new FieldViolation("endDate", "不能为空")));
    }

    @Test
    void updatesBasicInformation() {
        Instant later = NOW.plusSeconds(60);

        Project updated = create().update("新名称", "新客户", List.of(Cloud.TENCENT), START, END.plusDays(1), later);

        assertEquals("新名称", updated.name());
        assertEquals(List.of(Cloud.TENCENT), updated.clouds());
        assertEquals(END.plusDays(1), updated.endDate());
        assertEquals(later, updated.updatedAt());
        assertEquals(NOW, updated.createdAt(), "创建时间不变");
    }

    @Test
    void archivesAndUnarchives() {
        Instant later = NOW.plusSeconds(60);

        Project archived = create().archive(later);
        assertEquals(ProjectStatus.ARCHIVED, archived.status());
        assertEquals(later, archived.archivedAt());
        assertTrue(archived.isArchived());

        Project active = archived.unarchive(later.plusSeconds(60));
        assertEquals(ProjectStatus.ACTIVE, active.status());
        assertNull(active.archivedAt());
    }

    @Test
    void rejectsArchivingTwice() {
        Project archived = create().archive(NOW);

        BizException e = assertThrows(BizException.class, () -> archived.archive(NOW));

        assertEquals(40901, e.code());
    }

    @Test
    void rejectsUnarchivingActiveProject() {
        BizException e = assertThrows(BizException.class, () -> create().unarchive(NOW));

        assertEquals(40901, e.code());
    }

    @Test
    void rejectsEditingArchivedProject() {
        Project archived = create().archive(NOW);

        BizException e = assertThrows(BizException.class,
                () -> archived.update("新名称", "客户", List.of(Cloud.ALIYUN), START, END, NOW));

        assertEquals(40302, e.code());
    }

    @SuppressWarnings("unchecked")
    private static List<FieldViolation> violations(BizException e) {
        return (List<FieldViolation>) e.data();
    }
}
