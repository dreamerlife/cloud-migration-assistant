package com.cma.project.domain;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 项目持久化端口。租户条件由 MyBatis-Plus 租户插件自动追加（T1-02），实现不需显式带租户条件。
 */
public interface ProjectRepository {

    void insert(Project project);

    void update(Project project);

    Optional<Project> findById(UUID projectId);

    /** 按标识批量查询，按创建时间倒序；空集合返回空列表 */
    List<Project> findByIds(Collection<UUID> projectIds);
}
