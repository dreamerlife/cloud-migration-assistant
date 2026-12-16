package com.cma.auth.domain;

/** 密码校验与哈希（BCrypt，架构 8）；实现位于 infra，领域层不依赖具体算法 */
public interface PasswordVerifier {

    boolean matches(String rawPassword, String passwordHash);

    /** 生成密码哈希；供受邀客户首次设置密码使用 */
    String encode(String rawPassword);
}
