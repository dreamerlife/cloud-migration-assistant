package com.cma.common;

import java.util.EnumSet;
import java.util.Set;

import static com.cma.common.Role.ARCHITECT;
import static com.cma.common.Role.CUSTOMER;
import static com.cma.common.Role.ENGINEER;
import static com.cma.common.Role.PM;

/** PRD 2.1 角色权限表，前端 v-perm 与后端接口共用同一组权限码 */
public enum Permission {
    TASK(EnumSet.of(ENGINEER)),                         // 管理采集任务与凭据、导入资产清单
    MIGRATION(EnumSet.of(ENGINEER)),                    // 创建与执行数据迁移任务
    VIEW(EnumSet.of(ENGINEER, ARCHITECT, PM, CUSTOMER)),// 查看资源清单、依赖、评估结果（客户仅已定版）
    ADJUST(EnumSet.of(ARCHITECT)),                      // 调整策略、规格、应用归属、波次
    FREEZE(EnumSet.of(ARCHITECT, PM)),                  // 评估定版、生成报告
    SURVEY(EnumSet.of(ENGINEER, ARCHITECT, PM, CUSTOMER)),
    MEMBER(EnumSet.of(PM)),                             // 管理项目与成员
    WORKBENCH(EnumSet.of(ENGINEER, ARCHITECT, PM));     // 工作台、采集任务、迁移任务查看

    private final Set<Role> roles;

    Permission(Set<Role> roles) { this.roles = roles; }

    public boolean allowsAny(java.util.List<Role> assigned) {
        return assigned.stream().anyMatch(this::allows);
    }

    public boolean allows(Role role) { return roles.contains(role); }
}
