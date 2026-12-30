package com.cma.discovery.domain;

import java.util.Collection;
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

    /** 按任务标识批量查询任务名称（展示投影用）；空集合返回空列表 */
    List<CollectTask> findByIds(UUID tenantId, UUID projectId, Collection<UUID> taskIds);

    /** 仅更新非终态任务的运行时字段，返回是否实际写入。 */
    boolean updateRuntime(CollectTask task);

    /**
     * 删除任务及其附属数据：活动中的性能采样作业拒绝删除（40901）；已结束的采样作业、
     * 采样绑定随任务清理，重试任务仅解除 retry_of 引用而不删除。返回是否删除了任务本身。
     */
    boolean delete(UUID tenantId, UUID projectId, UUID taskId);

    /** 读取配置任务完成后的采样跳过原因（A-04）。 */
    List<SamplingSkip> findSamplingSkips(UUID tenantId, UUID projectId, UUID taskId);

    /** 追加去重后的采样跳过原因（A-04，幂等）。 */
    void appendSamplingSkips(UUID tenantId, UUID projectId, UUID taskId, List<SamplingSkip> skips);
}
