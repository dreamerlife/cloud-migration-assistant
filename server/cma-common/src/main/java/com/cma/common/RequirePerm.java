package com.cma.common;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明接口所需的权限码（PRD 2.1、架构 8）。标注在控制器方法或类上，由 cma-auth 的权限拦截器校验：
 * 先按项目解析当前用户的角色，再按 {@link Permission#allows(Role)} 判断，不满足返回 40301。
 * 未标注的接口只要求登录。
 */
@Documented
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequirePerm {

    Permission value();
}
