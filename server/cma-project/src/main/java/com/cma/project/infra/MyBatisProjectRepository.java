package com.cma.project.infra;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cma.common.ProjectStatus;
import com.cma.project.domain.Cloud;
import com.cma.project.domain.Project;
import com.cma.project.domain.ProjectRepository;
import org.springframework.stereotype.Repository;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 项目仓储的 MyBatis-Plus 实现 */
@Repository
public class MyBatisProjectRepository implements ProjectRepository {

    private final ProjectMapper mapper;

    public MyBatisProjectRepository(ProjectMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void insert(Project project) {
        mapper.insert(toEntity(project));
    }

    @Override
    public void update(Project project) {
        mapper.updateById(toEntity(project));
    }

    @Override
    public Optional<Project> findById(UUID projectId) {
        return Optional.ofNullable(mapper.selectById(projectId)).map(MyBatisProjectRepository::toDomain);
    }

    @Override
    public List<Project> findByIds(Collection<UUID> projectIds) {
        if (projectIds.isEmpty()) {
            return List.of();
        }
        List<ProjectEntity> rows = mapper.selectList(new QueryWrapper<ProjectEntity>()
                .in("id", projectIds)
                .orderByDesc("created_at"));
        return rows.stream().map(MyBatisProjectRepository::toDomain).toList();
    }

    private static ProjectEntity toEntity(Project project) {
        ProjectEntity entity = new ProjectEntity();
        entity.setId(project.id());
        entity.setTenantId(project.tenantId());
        entity.setName(project.name());
        entity.setCustomer(project.customer());
        entity.setClouds(project.clouds().stream().map(Cloud::code).toArray(String[]::new));
        entity.setStartDate(project.startDate());
        entity.setEndDate(project.endDate());
        entity.setStatus(project.status().name().toLowerCase());
        entity.setRetentionDays(project.retentionDays());
        entity.setArchivedAt(project.archivedAt());
        entity.setCreatedAt(project.createdAt());
        entity.setUpdatedAt(project.updatedAt());
        return entity;
    }

    private static Project toDomain(ProjectEntity entity) {
        List<Cloud> clouds = entity.getClouds() == null
                ? List.of()
                : Arrays.stream(entity.getClouds()).map(Cloud::fromCode).toList();
        return new Project(entity.getId(), entity.getTenantId(), entity.getName(), entity.getCustomer(), clouds,
                entity.getStartDate(), entity.getEndDate(),
                ProjectStatus.valueOf(entity.getStatus().toUpperCase()), entity.getRetentionDays(),
                entity.getArchivedAt(), entity.getCreatedAt(), entity.getUpdatedAt());
    }
}
