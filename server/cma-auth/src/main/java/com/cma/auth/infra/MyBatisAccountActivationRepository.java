package com.cma.auth.infra;

import com.cma.auth.domain.AccountActivation;
import com.cma.auth.domain.AccountActivationRepository;
import org.springframework.stereotype.Repository;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** 账号激活令牌仓储的 MyBatis 实现 */
@Repository
public class MyBatisAccountActivationRepository implements AccountActivationRepository {

    private final AccountActivationMapper mapper;
    private final Clock clock;

    public MyBatisAccountActivationRepository(AccountActivationMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    public boolean insert(AccountActivation activation, String tokenHash, UUID createdBy) {
        return mapper.insertActivation(activation.id(), activation.tenantId(), activation.userId(), tokenHash,
                activation.expiresAt(), createdBy, clock.instant()) > 0;
    }

    @Override
    public Optional<AccountActivation> findByTokenHash(String tokenHash) {
        return mapper.selectByTokenHash(tokenHash).stream().findFirst()
                .map(row -> new AccountActivation(row.getId(), row.getTenantId(), row.getUserId(), row.getEmail(),
                        row.getExpiresAt(), row.getAcceptedAt(), row.getRevokedAt()));
    }

    @Override
    public int markAccepted(UUID tenantId, UUID userId, UUID id, Instant acceptedAt) {
        return mapper.markAccepted(tenantId, userId, id, acceptedAt);
    }

    @Override
    public int revokeActive(UUID tenantId, UUID userId, Instant revokedAt) {
        return mapper.revokeActive(tenantId, userId, revokedAt);
    }
}
