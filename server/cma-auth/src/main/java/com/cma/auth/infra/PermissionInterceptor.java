package com.cma.auth.infra;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.Permission;
import com.cma.common.ProjectRoleContext;
import com.cma.common.ProjectRoleResolver;
import com.cma.common.RequirePerm;
import com.cma.common.Role;
import com.cma.common.TenantAware;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;
import java.util.UUID;

/**
 * 权限拦截器（T1-03，需求 PJ-04、PRD 2.1）：
 * 读取控制器上的 {@link RequirePerm}，按项目解析当前用户角色并校验权限码，不满足返回 40301。
 * 项目标识依次从路径变量 {@code projectId}、查询参数 {@code projectId}、请求头 {@code X-Project-Id} 解析；
 * 无法确定项目或用户不是该项目成员时同样返回 40301。校验通过后写入 {@link ProjectRoleContext}。
 */
@Component
public class PermissionInterceptor implements HandlerInterceptor {

    static final String PROJECT_ID_PARAM = "projectId";
    static final String PROJECT_ID_HEADER = "X-Project-Id";

    private final ProjectRoleResolver roleResolver;

    public PermissionInterceptor(ProjectRoleResolver roleResolver) {
        this.roleResolver = roleResolver;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        RequirePerm requirePerm = findRequirePerm(handler);
        if (requirePerm == null) {
            return true;
        }
        TenantAware principal = currentPrincipal();
        UUID projectId = resolveProjectId(request);
        if (projectId == null) {
            throw new BizException(ErrorCode.FORBIDDEN, "缺少项目上下文");
        }
        Role role = roleResolver.resolve(projectId, principal.userId())
                .orElseThrow(() -> new BizException(ErrorCode.FORBIDDEN, "不是该项目的成员"));
        Permission permission = requirePerm.value();
        if (!permission.allows(role)) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        ProjectRoleContext.set(projectId, role);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        ProjectRoleContext.clear();
    }

    private static RequirePerm findRequirePerm(Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return null;
        }
        RequirePerm onMethod = method.getMethodAnnotation(RequirePerm.class);
        return onMethod != null ? onMethod : method.getBeanType().getAnnotation(RequirePerm.class);
    }

    private static TenantAware currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof TenantAware principal)) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return principal;
    }

    private static UUID resolveProjectId(HttpServletRequest request) {
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (variables instanceof Map<?, ?> map && map.get(PROJECT_ID_PARAM) != null) {
            return parse(map.get(PROJECT_ID_PARAM).toString());
        }
        String fromParam = request.getParameter(PROJECT_ID_PARAM);
        if (fromParam != null && !fromParam.isBlank()) {
            return parse(fromParam);
        }
        String fromHeader = request.getHeader(PROJECT_ID_HEADER);
        if (fromHeader != null && !fromHeader.isBlank()) {
            return parse(fromHeader);
        }
        return null;
    }

    private static UUID parse(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new BizException(ErrorCode.BAD_REQUEST, "项目标识格式不正确");
        }
    }
}
