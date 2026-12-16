package com.cma.project.infra;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cma.common.ProjectStatus;
import com.cma.common.ProjectStatusResolver;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/** 项目状态查询（T1-04）：供归档守卫判断项目是否已归档 */
@Repository
public class MyBatisProjectStatusResolver implements ProjectStatusResolver {

    private final ProjectMapper mapper;

    public MyBatisProjectStatusResolver(ProjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<ProjectStatus> resolve(UUID projectId) {
        ProjectEntity entity = mapper.selectOne(new QueryWrapper<ProjectEntity>()
                .select("id", "status")
                .eq("id", projectId));
        if (entity == null || entity.getStatus() == null) {
            return Optional.empty();
        }
        return Optional.of(ProjectStatus.valueOf(entity.getStatus().toUpperCase()));
    }
}
