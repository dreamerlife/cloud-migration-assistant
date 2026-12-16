package com.cma.project.infra;

import com.cma.common.ProjectRoleResolver;
import com.cma.common.Role;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 项目成员角色解析（T1-03）：member 表中一个用户在同一个项目只有一个角色 */
@Repository
public class MyBatisProjectRoleResolver implements ProjectRoleResolver {

    private final MemberRoleMapper mapper;

    public MyBatisProjectRoleResolver(MemberRoleMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<Role> resolve(UUID projectId, UUID userId) {
        List<String> roles = mapper.selectRole(projectId, userId);
        if (roles.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(Role.valueOf(roles.get(0)));
    }
}
