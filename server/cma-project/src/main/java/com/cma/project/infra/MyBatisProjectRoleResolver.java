package com.cma.project.infra;

import com.cma.common.ProjectRoleResolver;
import com.cma.common.Role;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/** 项目成员角色解析（T1-03）：按项目读取完整角色集合 */
@Repository
public class MyBatisProjectRoleResolver implements ProjectRoleResolver {

    private final MemberRoleMapper mapper;

    public MyBatisProjectRoleResolver(MemberRoleMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<Role> resolve(UUID projectId, UUID userId) {
        List<String> roles = mapper.selectRoles(projectId, userId);
        if (roles.isEmpty()) {
            return List.of();
        }
        return Role.normalize(roles.stream().map(Role::valueOf).toList());
    }
}
