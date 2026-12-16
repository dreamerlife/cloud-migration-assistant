package com.cma.auth.domain;

/** 密码校验（BCrypt，架构 8）；实现位于 infra，领域层不依赖具体算法 */
public interface PasswordVerifier {

    boolean matches(String rawPassword, String passwordHash);
}
