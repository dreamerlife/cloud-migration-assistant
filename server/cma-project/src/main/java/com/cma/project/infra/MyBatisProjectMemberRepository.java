package com.cma.project.infra;

import com.cma.common.Role;
import com.cma.project.domain.ProjectMemberRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/** 项目成员仓储的 MyBatis 实现（角色查询见 MyBatisProjectRoleResolver） */
@Repository
public class MyBatisProjectMemberRepository implements ProjectMemberRepository {

    private final MemberMapper mapper;

    public MyBatisProjectMemberRepository(MemberMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void add(UUID projectId, UUID tenantId, UUID userId, Role role) {
        mapper.insertMember(projectId, tenantId, userId, role.name());
    }

    @Override
    public List<UUID> findProjectIdsByUser(UUID userId) {
        return mapper.selectProjectIdsByUser(userId);
    }
}
