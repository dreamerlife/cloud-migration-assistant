package com.cma.common;

import java.util.List;
import java.util.UUID;

/**
 * 查询用户在项目中的角色（PRD 2.1：权限按项目授予，服务方角色权限取并集，客户独立）。
 * 实现由项目模块提供，认证与权限校验只依赖本接口。
 */
public interface ProjectRoleResolver {

    /** 用户不是该项目成员时返回空 */
    List<Role> resolve(UUID projectId, UUID userId);
}
