package com.cma.common;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * 邀请持久化端口（PJ-03）。实现由项目模块提供，认证模块在"接受邀请"时只依赖本接口。
 * 接受邀请发生在登录之前，尚无租户上下文，因此按令牌摘要查询不带租户条件；
 * 其余读写一律带租户条件。
 */
public interface InvitationRepository {

    void insert(Invitation invitation, String tokenHash);

    /** 令牌摘要全库唯一；已过期或已接受的邀请同样返回，由调用方判断 */
    Optional<Invitation> findByTokenHash(String tokenHash);

    int markAccepted(UUID tenantId, UUID userId, UUID invitationId, Instant acceptedAt);

    int revokeActive(UUID tenantId, UUID userId, Instant revokedAt);
}
