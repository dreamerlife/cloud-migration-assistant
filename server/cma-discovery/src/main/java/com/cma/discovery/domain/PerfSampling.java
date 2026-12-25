package com.cma.discovery.domain;

import java.time.Instant;
import java.util.UUID;

/** 逐主机无代理采样作业（A-04，对应 perf_sampling 表）。 */
public record PerfSampling(UUID id, UUID tenantId, UUID projectId, UUID taskId, UUID nodeId, UUID hostId,
                           String target, String method, SamplingLifecycle lifecycle,
                           Instant lastSampledAt, int failureCount, String failureReason, Instant updatedAt) {

    public PerfSampling {
        if (id == null || tenantId == null || projectId == null || taskId == null || nodeId == null || hostId == null
                || target == null || target.isBlank() || method == null || lifecycle == null) {
            throw new IllegalArgumentException("采样作业字段不完整");
        }
        if (failureCount < 0) {
            throw new IllegalArgumentException("失败次数不能为负");
        }
        if (failureReason != null && failureReason.length() > 64) {
            failureReason = failureReason.substring(0, 64);
        }
    }

    public boolean active() {
        return switch (lifecycle.status()) {
            case PENDING, RUNNING, DEGRADED, STOPPING -> true;
            default -> false;
        };
    }

    public boolean running() {
        return switch (lifecycle.status()) {
            case PENDING, RUNNING, DEGRADED -> true;
            default -> false;
        };
    }

    public PerfSampling withLifecycle(SamplingLifecycle next, Instant now) {
        return new PerfSampling(id, tenantId, projectId, taskId, nodeId, hostId, target, method, next,
                lastSampledAt, failureCount, failureReason, now);
    }

    public PerfSampling withReport(SamplingLifecycle next, Instant sampledAt, int failures, String reason,
                                   Instant now) {
        return new PerfSampling(id, tenantId, projectId, taskId, nodeId, hostId, target, method, next,
                sampledAt != null ? sampledAt : lastSampledAt, failures, reason, now);
    }

    public PerfSampling withFailure(SamplingLifecycle next, int failures, String reason, Instant now) {
        return new PerfSampling(id, tenantId, projectId, taskId, nodeId, hostId, target, method, next,
                lastSampledAt, failures, reason, now);
    }
}
