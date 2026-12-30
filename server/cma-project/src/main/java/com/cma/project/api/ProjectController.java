package com.cma.project.api;

import com.cma.common.AllowArchivedWrite;
import com.cma.common.ApiResponse;
import com.cma.common.Permission;
import com.cma.common.ProjectRoleContext;
import com.cma.common.RequirePerm;
import com.cma.common.Role;
import com.cma.common.TenantAware;
import com.cma.project.app.ProjectService;
import com.cma.project.domain.Project;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 项目接口（T1-04，需求 PJ-01、PJ-02）。
 * 列表与创建是租户级操作，此时还没有项目上下文，只需登录；其余接口按项目角色校验权限。
 * 归档后写接口由归档守卫统一返回 40302，仅取消归档标注 {@link AllowArchivedWrite}。
 */
@RestController
@RequestMapping("/api/v1/projects")
public class ProjectController {

    private final ProjectService projectService;

    public ProjectController(ProjectService projectService) {
        this.projectService = projectService;
    }

    /** 项目列表：只返回当前用户参与的项目 */
    @GetMapping
    public ApiResponse<List<ProjectResponse>> list(@AuthenticationPrincipal TenantAware principal) {
        List<ProjectResponse> items = projectService.list(principal).stream()
                .map(m -> ProjectResponse.of(m.project(), m.roles()))
                .toList();
        return ApiResponse.ok(items);
    }

    /** 创建项目，创建人自动成为项目经理 */
    @PostMapping
    public ApiResponse<ProjectResponse> create(@AuthenticationPrincipal TenantAware principal,
                                               @Valid @RequestBody ProjectRequest request) {
        Project project = projectService.create(principal, request.name(), request.customer(), request.clouds(),
                request.startDate(), request.endDate());
        return ApiResponse.ok(ProjectResponse.of(project, List.of(Role.PM)));
    }

    @GetMapping("/{projectId}")
    @RequirePerm(Permission.VIEW)
    public ApiResponse<ProjectResponse> detail(@PathVariable UUID projectId) {
        return ApiResponse.ok(ProjectResponse.of(projectService.get(projectId), ProjectRoleContext.roles()));
    }

    @PutMapping("/{projectId}")
    @RequirePerm(Permission.MEMBER)
    public ApiResponse<ProjectResponse> update(@PathVariable UUID projectId,
                                               @Valid @RequestBody ProjectRequest request) {
        Project project = projectService.update(projectId, request.name(), request.customer(), request.clouds(),
                request.startDate(), request.endDate());
        return ApiResponse.ok(ProjectResponse.of(project, ProjectRoleContext.roles()));
    }

    @PostMapping("/{projectId}/archive")
    @RequirePerm(Permission.MEMBER)
    public ApiResponse<ProjectResponse> archive(@PathVariable UUID projectId) {
        return ApiResponse.ok(ProjectResponse.of(projectService.archive(projectId), ProjectRoleContext.roles()));
    }

    @PostMapping("/{projectId}/unarchive")
    @RequirePerm(Permission.MEMBER)
    @AllowArchivedWrite
    public ApiResponse<ProjectResponse> unarchive(@PathVariable UUID projectId) {
        return ApiResponse.ok(ProjectResponse.of(projectService.unarchive(projectId), ProjectRoleContext.roles()));
    }
}
