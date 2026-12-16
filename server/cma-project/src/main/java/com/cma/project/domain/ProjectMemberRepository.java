package com.cma.project.domain;

import com.cma.common.Role;

import java.util.List;
import java.util.UUID;

/**
 * 项目成员写入与查询端口（PJ-01 创建人成为项目经理；成员管理在 T1-05 扩展）。
 * 角色查询复用 {@link com.cma.common.ProjectRoleResolver}。
 */
public interface ProjectMemberRepository {

    void add(UUID projectId, UUID tenantId, UUID userId, Role role);

    /** 用户作为成员参与的项目标识 */
    List<UUID> findProjectIdsByUser(UUID userId);
}
