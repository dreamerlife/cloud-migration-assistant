package com.cma.common;

import java.util.Optional;
import java.util.UUID;

/**
 * 查询项目状态（PJ-02）。实现由项目模块提供；写接口的归档校验只依赖本接口。
 * 项目不存在时返回空，由业务层决定返回 40401。
 */
public interface ProjectStatusResolver {

    Optional<ProjectStatus> resolve(UUID projectId);
}
