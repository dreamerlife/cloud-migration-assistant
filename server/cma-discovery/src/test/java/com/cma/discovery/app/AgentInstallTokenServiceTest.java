package com.cma.discovery.app;

import com.cma.common.TokenDigests;
import com.cma.discovery.domain.AgentInstallToken;
import com.cma.discovery.domain.AgentInstallTokenRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentInstallTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-20T03:00:00Z");
    private final UUID tenantId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID nodeId = UUID.randomUUID();

    private AgentInstallTokenRepository repo;
    private ActiveProjectGuard guard;
    private AgentInstallTokenService service;

    @BeforeEach
    void setUp() {
        repo = mock(AgentInstallTokenRepository.class);
        guard = mock(ActiveProjectGuard.class);
        when(guard.isWritable(any())).thenReturn(true);
        service = new AgentInstallTokenService(repo, guard, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private AgentInstallToken token(UUID tokenId, UUID tokenProject, UUID tokenNode, int maxUses, int used,
                                    Instant expiresAt) {
        return new AgentInstallToken(tokenId, tenantId, tokenProject, tokenNode, maxUses, used,
                expiresAt, UUID.randomUUID(), NOW.minusSeconds(60));
    }

    @Test
    void consumesValidTokenByDigestOnly() {
        UUID tokenId = UUID.randomUUID();
        when(repo.findByTokenHash(tenantId, TokenDigests.sha256Hex("plain-token")))
                .thenReturn(Optional.of(token(tokenId, projectId, nodeId, 2, 0, NOW.plusSeconds(3600))));
        when(repo.consumeOne(tenantId, tokenId, NOW)).thenReturn(true);

        var grant = service.validateAndConsume(tenantId, projectId, nodeId, "plain-token");
        assertTrue(grant.isPresent());
        assertEquals(tokenId, grant.get().tokenId());
        verify(repo).consumeOne(tenantId, tokenId, NOW);
    }

    @Test
    void rejectsInvalidExpiredExhaustedWrongProjectOrNode() {
        UUID tokenId = UUID.randomUUID();
        // 未知令牌
        when(repo.findByTokenHash(eq(tenantId), any())).thenReturn(Optional.empty());
        assertTrue(service.validateAndConsume(tenantId, projectId, nodeId, "unknown").isEmpty());

        // 过期
        when(repo.findByTokenHash(tenantId, TokenDigests.sha256Hex("expired")))
                .thenReturn(Optional.of(token(tokenId, projectId, nodeId, 1, 0, NOW.minusSeconds(1))));
        assertTrue(service.validateAndConsume(tenantId, projectId, nodeId, "expired").isEmpty());

        // 已用完
        when(repo.findByTokenHash(tenantId, TokenDigests.sha256Hex("used")))
                .thenReturn(Optional.of(token(tokenId, projectId, nodeId, 1, 1, NOW.plusSeconds(3600))));
        assertTrue(service.validateAndConsume(tenantId, projectId, nodeId, "used").isEmpty());

        // 跨项目
        when(repo.findByTokenHash(tenantId, TokenDigests.sha256Hex("other-project")))
                .thenReturn(Optional.of(token(tokenId, UUID.randomUUID(), nodeId, 1, 0, NOW.plusSeconds(3600))));
        assertTrue(service.validateAndConsume(tenantId, projectId, nodeId, "other-project").isEmpty());

        // 绑定了其他节点
        when(repo.findByTokenHash(tenantId, TokenDigests.sha256Hex("other-node")))
                .thenReturn(Optional.of(token(tokenId, projectId, UUID.randomUUID(), 1, 0, NOW.plusSeconds(3600))));
        assertTrue(service.validateAndConsume(tenantId, projectId, nodeId, "other-node").isEmpty());

        // 并发消耗失败（consumeOne 返回 false）
        UUID raceId = UUID.randomUUID();
        when(repo.findByTokenHash(tenantId, TokenDigests.sha256Hex("race")))
                .thenReturn(Optional.of(token(raceId, projectId, null, 1, 0, NOW.plusSeconds(3600))));
        when(repo.consumeOne(tenantId, raceId, NOW)).thenReturn(false);
        assertTrue(service.validateAndConsume(tenantId, projectId, nodeId, "race").isEmpty());

        // 空令牌
        assertTrue(service.validateAndConsume(tenantId, projectId, nodeId, " ").isEmpty());
        // 过期/已用完/跨项目/跨节点均在消耗前被拒绝
        verify(repo, never()).consumeOne(eq(tenantId), eq(tokenId), any());
    }

    @Test
    void rejectsTokenWhenProjectArchived() {
        UUID tokenId = UUID.randomUUID();
        when(repo.findByTokenHash(tenantId, TokenDigests.sha256Hex("archived-token")))
                .thenReturn(Optional.of(token(tokenId, projectId, nodeId, 1, 0, NOW.plusSeconds(3600))));
        when(guard.isWritable(projectId)).thenReturn(false);
        assertTrue(service.validateAndConsume(tenantId, projectId, nodeId, "archived-token").isEmpty());
        verify(repo, never()).consumeOne(any(), any(), any());
    }
}
