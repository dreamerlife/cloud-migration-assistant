package com.cma.auth.domain;

import java.util.Optional;

/** 访问令牌（JWT，15 分钟）的签发与校验；实现位于 infra */
public interface AccessTokenIssuer {

    /** 为指定身份签发访问令牌 */
    String issue(CmaPrincipal principal);

    /** 校验并解析访问令牌；无效、过期或被篡改时返回空 */
    Optional<CmaPrincipal> parse(String token);

    /** 访问令牌有效秒数 */
    long accessTokenTtlSeconds();
}
