package com.cma.project.infra;

import com.cma.common.Role;
import com.cma.project.domain.ProjectMember;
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

    @Override
    public List<ProjectMember> findByProject(UUID projectId) {
        return mapper.selectMembers(projectId).stream()
                .map(row -> new ProjectMember(row.getUserId(), row.getEmail(), row.getName(),
                        Role.valueOf(row.getRole()), row.getPasswordHash() != null, row.isServiceEligible()))
                .toList();
    }

    @Override
    public void updateRole(UUID projectId, UUID userId, Role role) {
        mapper.updateRole(projectId, userId, role.name());
    }

    @Override
    public void remove(UUID projectId, UUID userId) {
        mapper.deleteMember(projectId, userId);
    }

    @Override
    public long countByRole(UUID projectId, Role role) {
        return mapper.countByRole(projectId, role.name());
    }

    @Override
    public boolean canServe(UUID tenantId, UUID userId) {
        return mapper.canServe(tenantId, userId);
    }
}
