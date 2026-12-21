package com.cma.discovery.domain;

import java.util.Optional;
import java.util.UUID;

/**
 * Agent 安装令牌仓储端口（T3-02）。表启用 FORCE RLS，所有操作须在租户上下文内执行。
 */
public interface AgentInstallTokenRepository {

    void insert(AgentInstallToken token, String tokenHash);

    Optional<AgentInstallToken> findByTokenHash(UUID tenantId, String tokenHash);

    boolean consumeOne(UUID tenantId, UUID tokenId, java.time.Instant now);

    /** 删除令牌（下发失败回滚用） */
    void delete(UUID tenantId, UUID projectId, UUID tokenId);
}
