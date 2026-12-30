package com.cma.auth.infra;

import com.cma.auth.domain.AuthUser;
import com.cma.auth.domain.UserAccountRepository;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.RequireAdmin;
import com.cma.common.TenantAware;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Optional;

/**
 * 管理员身份拦截器：读取控制器上的 {@link RequireAdmin}，每次请求按
 * principal.userId + principal.tenantId 从数据库读取 app_user.admin_level 校验（不信任令牌声明，权限变更立即生效）。
 * 未登录返回 40101，管理身份不匹配或账号不存在返回 40301。
 */
@Component
public class AdminInterceptor implements HandlerInterceptor {

    private final UserAccountRepository accounts;

    public AdminInterceptor(UserAccountRepository accounts) {
        this.accounts = accounts;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        RequireAdmin requireAdmin = findRequireAdmin(handler);
        if (requireAdmin == null) {
            return true;
        }
        TenantAware principal = currentPrincipal();
        Optional<AuthUser> user = accounts.findById(principal.userId(), principal.tenantId());
        if (user.isEmpty() || user.get().adminLevel() != requireAdmin.value()) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        return true;
    }

    private static RequireAdmin findRequireAdmin(Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return null;
        }
        RequireAdmin onMethod = method.getMethodAnnotation(RequireAdmin.class);
        return onMethod != null ? onMethod : method.getBeanType().getAnnotation(RequireAdmin.class);
    }

    private static TenantAware currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof TenantAware principal)) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return principal;
    }
}
