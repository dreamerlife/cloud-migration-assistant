package com.cma.common;

/**
 * 客户角色的数据范围（PRD 2.1）：客户只能查看已定版的评估结果与报告。
 * 评估、报告等查询在读取未定版数据前调用 {@link #requireFrozen()}，客户角色返回 40303。
 */
public final class CustomerScope {

    private CustomerScope() {}

    public static boolean isCustomer() {
        return ProjectRoleContext.roles().contains(Role.CUSTOMER);
    }

    /** 客户角色访问未定版数据时抛出 40303；其他角色放行 */
    public static void requireFrozen() {
        if (isCustomer()) {
            throw new BizException(ErrorCode.CUSTOMER_FROZEN_ONLY);
        }
    }
}
