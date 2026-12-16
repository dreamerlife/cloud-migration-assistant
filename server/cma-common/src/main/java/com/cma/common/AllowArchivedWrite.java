package com.cma.common;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 允许在已归档项目上执行的写接口（PJ-02）：归档后数据只读，默认所有写接口返回 40302，
 * 仅取消归档等少数接口标注本注解后放行。
 */
@Documented
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface AllowArchivedWrite {
}
