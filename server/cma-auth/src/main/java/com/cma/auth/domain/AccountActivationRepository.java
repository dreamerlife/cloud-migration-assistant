package com.cma.auth.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * 账号激活令牌持久化端口。account_activation 不启用行级安全（接受激活发生在登录之前），
 * 仅按令牌摘要全库查询；其余读写显式带 tenant_id 与 user_id。
 */
public interface AccountActivationRepository {

    /** 插入激活令牌；同一账号已有未消费未撤销令牌（唯一索引冲突）时返回 false */
    boolean insert(AccountActivation activation, String tokenHash, UUID createdBy);

    /** 令牌摘要全库唯一；已过期、已接受或已撤销的令牌同样返回，由调用方判断 */
    Optional<AccountActivation> findByTokenHash(String tokenHash);

    /** 标记已接受；已接受或已撤销时返回 0 */
    int markAccepted(UUID tenantId, UUID userId, UUID activationId, Instant acceptedAt);

    /** 撤销该账号全部未消费未撤销的激活令牌，返回撤销数量 */
    int revokeActive(UUID tenantId, UUID userId, Instant revokedAt);
}
