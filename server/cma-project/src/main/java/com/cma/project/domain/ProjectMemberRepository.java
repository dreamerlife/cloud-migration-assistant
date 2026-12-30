package com.cma.project.domain;

import com.cma.common.Role;

import java.util.List;
import java.util.UUID;

/**
 * 项目成员端口（PJ-01 创建人成为项目经理；PJ-03 成员管理）。
 * 角色查询复用 {@link com.cma.common.ProjectRoleResolver}。
 */
public interface ProjectMemberRepository {

    void add(UUID projectId, UUID tenantId, UUID userId, List<Role> roles);

    /** 用户作为成员参与的项目标识 */
    List<UUID> findProjectIdsByUser(UUID userId);

    /** 项目成员列表，按邮箱排序 */
    List<ProjectMember> findByProject(UUID projectId);

    void updateRoles(UUID projectId, UUID userId, List<Role> roles);

    void remove(UUID projectId, UUID userId);

    /** 项目中担任指定角色的人数 */
    long countByRole(UUID projectId, Role role);

    /** 仅已设置密码的服务方账号能获得新的服务方角色。 */
    boolean canServe(UUID tenantId, UUID userId);

    /** 在同一事务内串行执行项目经理人数检查、角色变更和移除。 */
    void lockProject(UUID projectId);
}
