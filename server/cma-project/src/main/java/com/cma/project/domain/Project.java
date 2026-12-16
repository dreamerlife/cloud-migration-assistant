package com.cma.project.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.common.ProjectStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 项目（PJ-01、PJ-02）。领域规则集中在构造与状态迁移方法中，不依赖框架。
 * 归档后数据只读，写接口的拦截由 cma-auth 的归档守卫统一处理。
 */
public record Project(UUID id, UUID tenantId, String name, String customer, List<Cloud> clouds,
                      LocalDate startDate, LocalDate endDate, ProjectStatus status, int retentionDays,
                      Instant archivedAt, Instant createdAt, Instant updatedAt) {

    private static final int MAX_NAME_LENGTH = 128;
    private static final int DEFAULT_RETENTION_DAYS = 180;

    /** 新建项目：状态为进行中，保留期取默认值（PJ-06 的调整在二期） */
    public static Project create(UUID id, UUID tenantId, String name, String customer, List<Cloud> clouds,
                                 LocalDate startDate, LocalDate endDate, Instant now) {
        List<FieldViolation> violations = validate(name, customer, clouds, startDate, endDate);
        if (!violations.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, ErrorCode.BAD_REQUEST.message(), violations);
        }
        return new Project(id, tenantId, name.trim(), customer.trim(), List.copyOf(clouds), startDate, endDate,
                ProjectStatus.ACTIVE, DEFAULT_RETENTION_DAYS, null, now, now);
    }

    /** 编辑基本信息；归档项目不可编辑（由归档守卫统一拦截，此处为领域兜底） */
    public Project update(String name, String customer, List<Cloud> clouds,
                          LocalDate startDate, LocalDate endDate, Instant now) {
        requireActive();
        List<FieldViolation> violations = validate(name, customer, clouds, startDate, endDate);
        if (!violations.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, ErrorCode.BAD_REQUEST.message(), violations);
        }
        return new Project(id, tenantId, name.trim(), customer.trim(), List.copyOf(clouds), startDate, endDate,
                status, retentionDays, archivedAt, createdAt, now);
    }

    /** 归档：记录归档时间；已归档时返回 40901 */
    public Project archive(Instant now) {
        if (status == ProjectStatus.ARCHIVED) {
            throw new BizException(ErrorCode.CONFLICT, "项目已归档");
        }
        return new Project(id, tenantId, name, customer, clouds, startDate, endDate,
                ProjectStatus.ARCHIVED, retentionDays, now, createdAt, now);
    }

    /** 取消归档：恢复可写；未归档时返回 40901 */
    public Project unarchive(Instant now) {
        if (status == ProjectStatus.ACTIVE) {
            throw new BizException(ErrorCode.CONFLICT, "项目未归档");
        }
        return new Project(id, tenantId, name, customer, clouds, startDate, endDate,
                ProjectStatus.ACTIVE, retentionDays, null, createdAt, now);
    }

    public boolean isArchived() {
        return status == ProjectStatus.ARCHIVED;
    }

    private void requireActive() {
        if (isArchived()) {
            throw new BizException(ErrorCode.PROJECT_ARCHIVED);
        }
    }

    private static List<FieldViolation> validate(String name, String customer, List<Cloud> clouds,
                                                 LocalDate startDate, LocalDate endDate) {
        List<FieldViolation> violations = new ArrayList<>();
        if (name == null || name.isBlank()) {
            violations.add(new FieldViolation("name", "不能为空"));
        } else if (name.trim().length() > MAX_NAME_LENGTH) {
            violations.add(new FieldViolation("name", "最大为 " + MAX_NAME_LENGTH));
        }
        if (customer == null || customer.isBlank()) {
            violations.add(new FieldViolation("customer", "不能为空"));
        } else if (customer.trim().length() > MAX_NAME_LENGTH) {
            violations.add(new FieldViolation("customer", "最大为 " + MAX_NAME_LENGTH));
        }
        if (clouds == null || clouds.isEmpty()) {
            violations.add(new FieldViolation("clouds", "至少选择一个目标云"));
        } else {
            // 不可变列表的 contains(null) 会抛 NPE，逐项判断
            for (Cloud cloud : clouds) {
                if (cloud == null) {
                    violations.add(new FieldViolation("clouds", "存在不支持的目标云"));
                    break;
                }
            }
        }
        if (startDate == null) {
            violations.add(new FieldViolation("startDate", "不能为空"));
        }
        if (endDate == null) {
            violations.add(new FieldViolation("endDate", "不能为空"));
        }
        if (startDate != null && endDate != null && endDate.isBefore(startDate)) {
            violations.add(new FieldViolation("endDate", "不能早于开始日期"));
        }
        return violations;
    }
}
