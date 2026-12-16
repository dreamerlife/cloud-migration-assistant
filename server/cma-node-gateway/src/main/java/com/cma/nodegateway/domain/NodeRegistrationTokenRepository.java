package com.cma.nodegateway.domain;

import java.time.Instant;
import java.util.Optional;

/**
 * 注册令牌仓储端口。node_registration_token 不启用行级安全（注册请求尚无租户上下文），
 * 令牌摘要全库唯一，实现按摘要查询即可。
 */
public interface NodeRegistrationTokenRepository {

    void insert(NodeRegistrationToken token, String tokenHash);

    Optional<NodeRegistrationToken> findByTokenHash(String tokenHash);

    /** 标记已使用；返回 false 表示令牌已被并发消费 */
    boolean markUsed(String tokenHash, Instant usedAt);
}
