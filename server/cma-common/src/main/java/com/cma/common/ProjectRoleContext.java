package com.cma.common;

import java.util.List;
import java.util.UUID;

/**
 * 当前请求的项目与角色，由权限拦截器在通过校验后写入，业务代码只读。
 * 请求结束清理；未标注 {@link RequirePerm} 的接口不写本上下文。
 */
public final class ProjectRoleContext {

    private static final ThreadLocal<UUID> PROJECT = new ThreadLocal<>();
    private static final ThreadLocal<List<Role>> ROLES = new ThreadLocal<>();

    private ProjectRoleContext() {}

    public static void set(UUID projectId, List<Role> roles) {
        ROLES.set(Role.normalize(roles));
        PROJECT.set(projectId);
    }

    public static UUID projectId() { return PROJECT.get(); }

    public static List<Role> roles() {
        List<Role> roles = ROLES.get();
        return roles == null ? List.of() : roles;
    }

    public static void clear() {
        PROJECT.remove();
        ROLES.remove();
    }
}
