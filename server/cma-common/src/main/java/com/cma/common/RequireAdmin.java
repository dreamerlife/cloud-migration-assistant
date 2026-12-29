package com.cma.common;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明接口所需的账号级管理身份（平台管理员 / 租户管理员）。
 * 标注在控制器方法或类上，由 cma-auth 的管理员拦截器按 principal.userId + principal.tenantId
 * 每次请求从数据库校验 app_user.admin_level，不满足返回 40301，未登录返回 40101。
 */
@Documented
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequireAdmin {

    AdminLevel value();
}
