package com.cma.nodegateway.domain;

import java.util.Optional;
import java.util.UUID;

/**
 * Agent 安装令牌校验端口（T3-03）：由 cma-discovery 实现，在 cma-app 装配。
 * 校验令牌摘要、有效期、使用次数、所属项目/节点后原子消耗一次使用额度。
 */
public interface AgentInstallTokenValidator {

    Optional<Grant> validateAndConsume(UUID tenantId, UUID projectId, UUID nodeId, String token);

    /** 校验通过后的授权信息 */
    record Grant(UUID tokenId, UUID projectId) {
    }
}
