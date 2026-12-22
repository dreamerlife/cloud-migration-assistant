package com.cma.perf.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * 无代理采样指标授权校验端口（A-04）。实现由 cma-app 装配 discovery 的采样作业仓储：
 * 仅允许租户/项目/节点下已授权作业、且样本时间位于有效区间内的指标点入库。
 */
public interface SamplingPointAuthorizer {

    /** 校验采样点归属与时间窗口，返回授权作业的主机标识；不合法返回空。 */
    Optional<UUID> resolveHost(UUID tenantId, UUID projectId, UUID nodeId, String samplingId, Instant ts);
}
