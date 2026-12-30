package com.cma.project.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;
import com.cma.common.Ids;
import com.cma.common.ProjectRoleResolver;
import com.cma.common.Role;
import com.cma.common.TenantAware;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import com.cma.project.domain.ActiveTaskStopper;
import com.cma.project.domain.Cloud;
import com.cma.project.domain.Project;
import com.cma.project.domain.ProjectMemberRepository;
import com.cma.project.domain.ProjectRepository;
import com.cma.project.domain.ProjectSamplingStopper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 项目用例（T1-04，需求 PJ-01、PJ-02）：
 * 创建（创建人成为项目经理）、列表（当前用户参与的项目）、详情、编辑、归档（停止采集任务）、取消归档。
 * 归档后的写操作由 cma-auth 的归档守卫统一返回 40302，领域层只做兜底。
 */
@Service
public class ProjectService {

    private final ProjectRepository projects;
    private final ProjectMemberRepository members;
    private final ProjectRoleResolver roleResolver;
    private final ActiveTaskStopper taskStopper;
    private final AuditService auditService;
    private final Clock clock;
    private ProjectSamplingStopper samplingStopper;

    @Autowired(required = false)
    public void setSamplingStopper(ProjectSamplingStopper samplingStopper) {
        this.samplingStopper = samplingStopper;
    }

    public ProjectService(ProjectRepository projects, ProjectMemberRepository members,
                          ProjectRoleResolver roleResolver, ActiveTaskStopper taskStopper,
                          AuditService auditService, Clock clock) {
        this.projects = projects;
        this.members = members;
        this.roleResolver = roleResolver;
        this.taskStopper = taskStopper;
        this.auditService = auditService;
        this.clock = clock;
    }

    /** 创建项目，创建人自动成为该项目的项目经理（PJ-01） */
    @Transactional
    public Project create(TenantAware creator, String name, String customer, List<String> cloudCodes,
                          LocalDate startDate, LocalDate endDate) {
        Instant now = clock.instant();
        Project project = Project.create(Ids.uuidv7(), creator.tenantId(), name, customer,
                toClouds(cloudCodes), startDate, endDate, now);
        if (!members.canServe(creator.tenantId(), creator.userId())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅已激活的服务方账号可创建项目");
        }
        projects.insert(project);
        members.add(project.id(), project.tenantId(), creator.userId(), List.of(Role.PM));
        auditService.record(project.id(), AuditActions.PROJECT_CREATE, project.name(),
                Map.of("customer", project.customer(), "clouds", codesOf(cloudCodes)));
        return project;
    }

    /** 项目列表：只返回当前用户作为成员参与的项目，并带出本人在项目中的角色 */
    public List<ProjectMembership> list(TenantAware user) {
        List<UUID> projectIds = members.findProjectIdsByUser(user.userId());
        if (projectIds.isEmpty()) {
            return List.of();
        }
        return projects.findByIds(projectIds).stream()
                .map(project -> new ProjectMembership(project,
                        roleResolver.resolve(project.id(), user.userId())))
                .toList();
    }

    public Project get(UUID projectId) {
        return projects.findById(projectId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "项目不存在"));
    }

    public Project update(UUID projectId, String name, String customer, List<String> cloudCodes,
                          LocalDate startDate, LocalDate endDate) {
        Project updated = get(projectId).update(name, customer, toClouds(cloudCodes), startDate, endDate,
                clock.instant());
        projects.update(updated);
        auditService.record(projectId, AuditActions.PROJECT_UPDATE, updated.name(),
                Map.of("customer", updated.customer(), "clouds", codesOf(cloudCodes)));
        return updated;
    }

    /** 归档：数据只读、停止采集任务（PJ-02）；Agent 保持安装状态直到卸载，不做处理 */
    @Transactional
    public Project archive(UUID projectId) {
        Project archived = get(projectId).archive(clock.instant());
        projects.update(archived);
        int stopped = taskStopper.stopActiveTasks(projectId);
        int stoppedSampling = samplingStopper == null ? 0
                : samplingStopper.stopProjectSampling(archived.tenantId(), projectId);
        auditService.record(projectId, AuditActions.PROJECT_ARCHIVE, archived.name(),
                Map.of("stoppedTasks", stopped, "stoppedSampling", stoppedSampling));
        return archived;
    }

    public Project unarchive(UUID projectId) {
        Project active = get(projectId).unarchive(clock.instant());
        projects.update(active);
        auditService.record(projectId, AuditActions.PROJECT_UNARCHIVE, active.name(), Map.of());
        return active;
    }

    private static List<Cloud> toClouds(List<String> codes) {
        if (codes == null) {
            return List.of();
        }
        try {
            return codes.stream().map(Cloud::fromCode).toList();
        } catch (BizException e) {
            throw new BizException(ErrorCode.BAD_REQUEST, e.getMessage(),
                    List.of(new FieldViolation("clouds", e.getMessage())));
        }
    }

    /** 审计详情不接受 null 值（Map.of 不允许 null），空值统一记为空列表 */
    private static List<String> codesOf(List<String> codes) {
        return codes == null ? List.of() : codes;
    }

    /** 项目与当前用户在其中的角色 */
    public record ProjectMembership(Project project, List<Role> roles) {}
}
