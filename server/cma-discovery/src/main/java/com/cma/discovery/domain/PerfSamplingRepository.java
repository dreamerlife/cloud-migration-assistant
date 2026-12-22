package com.cma.discovery.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 逐主机采样作业与目标绑定仓储端口（A-04）。所有查询与写入显式带租户条件，受 FORCE RLS 约束。 */
public interface PerfSamplingRepository {

    void insert(PerfSampling sampling);

    /** 乐观并发更新：仅当 revision 与 expectedRevision 一致时写入，返回是否更新成功。 */
    boolean update(PerfSampling sampling, long expectedRevision);

    Optional<PerfSampling> find(UUID tenantId, UUID projectId, UUID id);

    List<PerfSampling> findByTask(UUID tenantId, UUID projectId, UUID taskId);

    List<PerfSampling> findPageByTask(UUID tenantId, UUID projectId, UUID taskId, long offset, int limit);

    long countByTask(UUID tenantId, UUID projectId, UUID taskId);

    Optional<PerfSampling> findActiveByHost(UUID tenantId, UUID projectId, UUID hostId);

    Optional<PerfSampling> findLatestByHost(UUID tenantId, UUID projectId, UUID hostId);

    /** 调度器逐租户读取全部未结束作业（含 stopping）。 */
    List<PerfSampling> findAllActive(UUID tenantId);

    /** 归档撤销：同一事务内把项目全部未结束作业置为 stopping/project_archived。 */
    int stopActiveForProject(UUID tenantId, UUID projectId, Instant now);

    /** 记录配置任务目标到已合并主机的绑定；重复上报幂等。 */
    void saveBinding(UUID tenantId, UUID projectId, UUID taskId, String target, UUID hostId);

    List<PerfSamplingBinding> findBindings(UUID tenantId, UUID projectId, UUID taskId);

    boolean hostExists(UUID tenantId, UUID projectId, UUID hostId);

    boolean hasRecentAgentMetric(UUID tenantId, UUID projectId, UUID hostId, Instant since);

    /** 配置任务目标与已合并主机的绑定。 */
    record PerfSamplingBinding(String target, UUID hostId) {}
}
