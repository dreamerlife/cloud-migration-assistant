package com.cma.platform.tenant;

import com.cma.common.TenantAware;
import com.cma.common.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 租户上下文过滤器（T1-02，架构 5.4）：认证完成后把主体中的租户与用户写入 {@link TenantContext}，
 * 请求结束清理。未认证请求不写上下文，租户插件与行级安全按"无租户"处理（查不到数据）。
 * 本过滤器排在 Spring Security 过滤链之后执行（默认最低优先级）。
 */
@Component
public class TenantContextFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.getPrincipal() instanceof TenantAware principal) {
                TenantContext.set(principal.tenantId().toString(), principal.userId().toString());
            }
            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }
}
