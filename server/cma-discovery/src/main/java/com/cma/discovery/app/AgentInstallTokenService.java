package com.cma.discovery.app;

import com.cma.common.TokenDigests;
import com.cma.discovery.domain.AgentInstallToken;
import com.cma.discovery.domain.AgentInstallTokenRepository;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Agent 安装令牌校验与消耗（T3-03）：令牌只保存 SHA-256 摘要，校验有效期、剩余次数、
 * 所属项目与节点后原子消耗一次；失败统一返回空，不区分具体原因。
 * 节点网关通过 cma-app 中的适配器调用本服务（业务模块之间不直接依赖）。
 */
@Service
public class AgentInstallTokenService {

    private final AgentInstallTokenRepository tokenRepository;
    private final ActiveProjectGuard projectGuard;
    private final Clock clock;

    public AgentInstallTokenService(AgentInstallTokenRepository tokenRepository, ActiveProjectGuard projectGuard,
                                    Clock clock) {
        this.tokenRepository = tokenRepository;
        this.projectGuard = projectGuard;
        this.clock = clock;
    }

    public record TokenGrant(UUID tokenId, UUID projectId) {
    }

    public Optional<TokenGrant> validateAndConsume(UUID tenantId, UUID projectId, UUID nodeId, String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String hash = TokenDigests.sha256Hex(token.trim());
        Optional<AgentInstallToken> found = tokenRepository.findByTokenHash(tenantId, hash);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        AgentInstallToken record = found.get();
        Instant now = clock.instant();
        if (record.expired(now) || record.exhausted()) {
            return Optional.empty();
        }
        if (!record.projectId().equals(projectId)) {
            return Optional.empty();
        }
        if (record.nodeId() != null && !record.nodeId().equals(nodeId)) {
            return Optional.empty();
        }
        // 归档项目拒绝换证（节点上报路径无 HTTP 归档拦截器，在此显式校验）
        if (!projectGuard.isWritable(record.projectId())) {
            return Optional.empty();
        }
        if (!tokenRepository.consumeOne(tenantId, record.id(), now)) {
            return Optional.empty();
        }
        return Optional.of(new TokenGrant(record.id(), record.projectId()));
    }
}
