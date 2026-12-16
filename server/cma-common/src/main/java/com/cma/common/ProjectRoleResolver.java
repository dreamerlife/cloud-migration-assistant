package com.cma.common;

import java.util.Optional;
import java.util.UUID;

/**
 * 查询用户在项目中的角色（PRD 2.1：权限按项目授予，一个用户在同一项目中只有一个角色）。
 * 实现由项目模块提供，认证与权限校验只依赖本接口。
 */
public interface ProjectRoleResolver {

    /** 用户不是该项目成员时返回空 */
    Optional<Role> resolve(UUID projectId, UUID userId);
}
