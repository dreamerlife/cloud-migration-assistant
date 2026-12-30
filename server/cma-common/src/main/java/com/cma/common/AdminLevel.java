package com.cma.common;

/**
 * 账号级管理身份（与项目角色 {@link Role} 正交）：平台管理员与租户管理员。
 * 普通账号无管理身份（数据库为空）。
 */
public enum AdminLevel {
    /** 平台管理员：创建客户租户与首个租户管理员，不访问租户项目业务数据 */
    PLATFORM_ADMIN,
    /** 租户管理员：在本租户内开通与查看账号 */
    TENANT_ADMIN
}
