package com.cma.auth.infra;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 注册管理员身份、权限与归档守卫拦截器（T1-03、T1-04）：作用于全部控制器。
 * 顺序为管理员校验在前、权限校验其后、归档只读校验在后：先确认管理身份，再确认项目角色，最后判断项目是否已归档。
 */
@Configuration
public class PermissionWebConfig implements WebMvcConfigurer {

    private final AdminInterceptor adminInterceptor;
    private final PermissionInterceptor permissionInterceptor;
    private final ArchivedProjectInterceptor archivedProjectInterceptor;

    public PermissionWebConfig(AdminInterceptor adminInterceptor,
                               PermissionInterceptor permissionInterceptor,
                               ArchivedProjectInterceptor archivedProjectInterceptor) {
        this.adminInterceptor = adminInterceptor;
        this.permissionInterceptor = permissionInterceptor;
        this.archivedProjectInterceptor = archivedProjectInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(adminInterceptor).order(Ordered.HIGHEST_PRECEDENCE);
        registry.addInterceptor(permissionInterceptor).order(Ordered.HIGHEST_PRECEDENCE + 1);
        registry.addInterceptor(archivedProjectInterceptor).order(Ordered.HIGHEST_PRECEDENCE + 2);
    }
}
