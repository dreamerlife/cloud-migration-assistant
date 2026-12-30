package com.cma.project.infra;

import com.cma.common.Invitation;
import com.cma.common.InvitationRepository;
import com.cma.common.Role;
import com.cma.common.TenantContext;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** 邀请仓储的 MyBatis 实现（PJ-03） */
@Repository
public class MyBatisInvitationRepository implements InvitationRepository {

    private final InvitationMapper mapper;

    public MyBatisInvitationRepository(InvitationMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void insert(Invitation invitation, String tokenHash) {
        mapper.insertInvitation(invitation.id(), invitation.tenantId(), invitation.projectId(),
                invitation.userId(), tokenHash, invitation.role().name(), invitation.expiresAt(),
                UUID.fromString(TenantContext.userId()));
    }

    @Override
    public Optional<Invitation> findByTokenHash(String tokenHash) {
        return mapper.selectByTokenHash(tokenHash).stream().findFirst().map(row -> new Invitation(
                row.getId(), row.getTenantId(), row.getProjectId(), row.getUserId(), row.getEmail(),
                Role.valueOf(row.getRole()), row.getExpiresAt(), row.getAcceptedAt()));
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
