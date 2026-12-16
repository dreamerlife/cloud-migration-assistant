package com.cma.auth.infra;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 注册权限与归档守卫拦截器（T1-03、T1-04）：作用于全部控制器。
 * 顺序为权限校验在前、归档只读校验在后：先确认角色有权操作，再判断项目是否已归档。
 */
@Configuration
public class PermissionWebConfig implements WebMvcConfigurer {

    private final PermissionInterceptor permissionInterceptor;
    private final ArchivedProjectInterceptor archivedProjectInterceptor;

    public PermissionWebConfig(PermissionInterceptor permissionInterceptor,
                               ArchivedProjectInterceptor archivedProjectInterceptor) {
        this.permissionInterceptor = permissionInterceptor;
        this.archivedProjectInterceptor = archivedProjectInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(permissionInterceptor).order(Ordered.HIGHEST_PRECEDENCE);
        registry.addInterceptor(archivedProjectInterceptor).order(Ordered.HIGHEST_PRECEDENCE + 1);
    }
}
