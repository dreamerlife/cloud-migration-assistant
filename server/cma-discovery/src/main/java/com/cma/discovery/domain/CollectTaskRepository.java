package com.cma.discovery.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 采集任务仓储端口（T2-07）。collect_task 表启用并强制行级安全，
 * 所有语句显式带 tenant_id，由数据库策略与应用条件双重隔离。
 */
public interface CollectTaskRepository {

    void insert(CollectTask task);

    Optional<CollectTask> find(UUID tenantId, UUID projectId, UUID taskId);

    List<CollectTask> findPage(UUID tenantId, UUID projectId, long offset, int limit);

    long count(UUID tenantId, UUID projectId);

    /** 进度推送快照使用：最近创建的任务（最多 200 条，按创建时间倒序） */
    List<CollectTask> findRecent(UUID tenantId, UUID projectId, int limit);

    /** 更新运行时字段：status、percent、failures、updated_at、started_at、finished_at */
    void updateRuntime(CollectTask task);

    boolean delete(UUID tenantId, UUID projectId, UUID taskId);
}
