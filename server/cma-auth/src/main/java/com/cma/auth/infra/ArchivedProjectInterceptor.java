package com.cma.auth.infra;

import com.cma.common.AllowArchivedWrite;
import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.ProjectStatus;
import com.cma.common.ProjectStatusResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Set;
import java.util.UUID;

/**
 * 归档项目只读守卫（T1-04，需求 PJ-02）：归档后所有写接口返回 40302。
 * 只拦截写方法（POST、PUT、PATCH、DELETE）且能解析出项目的请求；读接口放行，
 * 标注 {@link AllowArchivedWrite} 的接口（如取消归档）放行，项目不存在时放行由业务层返回 40401。
 */
@Component
public class ArchivedProjectInterceptor implements HandlerInterceptor {

    private static final Set<String> WRITE_METHODS =
            Set.of(HttpMethod.POST.name(), HttpMethod.PUT.name(), HttpMethod.PATCH.name(), HttpMethod.DELETE.name());

    private final ProjectStatusResolver statusResolver;

    public ArchivedProjectInterceptor(ProjectStatusResolver statusResolver) {
        this.statusResolver = statusResolver;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!WRITE_METHODS.contains(request.getMethod()) || !(handler instanceof HandlerMethod method)) {
            return true;
        }
        if (isAllowed(method)) {
            return true;
        }
        UUID projectId = ProjectIdResolver.resolve(request);
        if (projectId == null) {
            return true;
        }
        if (statusResolver.resolve(projectId).filter(ProjectStatus.ARCHIVED::equals).isPresent()) {
            throw new BizException(ErrorCode.PROJECT_ARCHIVED);
        }
        return true;
    }

    private static boolean isAllowed(HandlerMethod method) {
        return method.hasMethodAnnotation(AllowArchivedWrite.class)
                || method.getBeanType().isAnnotationPresent(AllowArchivedWrite.class);
    }
}
