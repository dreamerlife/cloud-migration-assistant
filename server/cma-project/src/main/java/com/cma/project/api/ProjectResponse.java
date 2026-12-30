package com.cma.project.api;

import com.cma.common.Role;
import com.cma.project.domain.Cloud;
import com.cma.project.domain.Project;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * 项目响应。列表接口附带当前用户在该项目中的角色（前端用于菜单与按钮权限）。
 *
 * @param roles 当前用户在该项目中的全部角色
 */
public record ProjectResponse(UUID id, String name, String customer, List<String> clouds,
                              LocalDate startDate, LocalDate endDate, String status, int retentionDays,
                              Instant archivedAt, Instant createdAt, Instant updatedAt, List<Role> roles) {

    public static ProjectResponse of(Project project, List<Role> roles) {
        return new ProjectResponse(project.id(), project.name(), project.customer(),
                project.clouds().stream().map(Cloud::code).toList(),
                project.startDate(), project.endDate(), project.status().name().toLowerCase(),
                project.retentionDays(), project.archivedAt(), project.createdAt(), project.updatedAt(), roles);
    }
}
