package com.cma.common;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/** 声明顺序也是持久化和 API 的角色顺序。 */
public enum Role {
    ENGINEER, ARCHITECT, PM, CUSTOMER;

    public static List<Role> normalize(List<Role> roles) {
        if (roles == null || roles.isEmpty() || roles.size() > 3 || roles.stream().anyMatch(Objects::isNull)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请选择一至三个项目角色");
        }
        EnumSet<Role> distinct = EnumSet.copyOf(roles);
        if (roles.size() != distinct.size()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "项目角色不能重复");
        }
        if (distinct.contains(CUSTOMER) && distinct.size() != 1) {
            throw new BizException(ErrorCode.BAD_REQUEST, "客户角色不能与服务方角色同时选择");
        }
        return List.copyOf(distinct);
    }
}
