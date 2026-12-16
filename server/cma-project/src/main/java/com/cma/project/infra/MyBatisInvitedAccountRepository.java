package com.cma.project.infra;

import com.cma.common.Ids;
import com.cma.project.domain.InvitedAccountRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/** 受邀账号仓储的 MyBatis 实现 */
@Repository
public class MyBatisInvitedAccountRepository implements InvitedAccountRepository {

    private final InvitedAccountMapper mapper;

    public MyBatisInvitedAccountRepository(InvitedAccountMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<InvitedAccount> findByEmail(UUID tenantId, String email) {
        return mapper.selectByEmail(tenantId, email).stream()
                .findFirst()
                .map(row -> new InvitedAccount(row.getId(), row.getEmail(), row.getName(),
                        row.getPasswordHash() != null));
    }

    @Override
    public UUID create(UUID tenantId, String email, String name) {
        UUID id = Ids.uuidv7();
        mapper.insertAccount(id, tenantId, email, name);
        return id;
    }
}
