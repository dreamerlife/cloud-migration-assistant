package com.cma.discovery.domain;

import com.cma.common.CollectTaskStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 采集任务（T2-07，对应 {@code collect_task}）。状态词表见 {@link CollectTaskStatus}；
 * 失败明细保存在 {@code failures}，重试失败主机时以其中的 target 为准。
 */
public record CollectTask(
        UUID id,
        UUID tenantId,
        UUID projectId,
        UUID nodeId,
        String name,
        String method,
        List<String> targets,
        CollectTaskOptions options,
        CollectTaskStatus status,
        int percent,
        List<CollectTaskFailure> failures,
        UUID createdBy,
        UUID retryOf,
        Instant createdAt,
        Instant updatedAt,
        Instant startedAt,
        Instant finishedAt,
        SamplingSummary sampling) {

    public CollectTask(UUID id, UUID tenantId, UUID projectId, UUID nodeId, String name, String method,
                       List<String> targets, CollectTaskOptions options, CollectTaskStatus status, int percent,
                       List<CollectTaskFailure> failures, UUID createdBy, UUID retryOf, Instant createdAt,
                       Instant updatedAt, Instant startedAt, Instant finishedAt) {
        this(id, tenantId, projectId, nodeId, name, method, targets, options, status, percent, failures,
                createdBy, retryOf, createdAt, updatedAt, startedAt, finishedAt, SamplingSummary.empty(options));
    }

    public CollectTask {
        targets = targets == null ? List.of() : List.copyOf(targets);
        failures = failures == null ? List.of() : List.copyOf(failures);
    }

    public boolean terminal() {
        return status.terminal();
    }

    /** 节点上报进度/状态后的新实例（保持其余字段不变） */
    public CollectTask withReported(CollectTaskStatus newStatus, int newPercent, List<CollectTaskFailure> newFailures,
                                    Instant now) {
        Instant started = startedAt != null ? startedAt
                : (newStatus == CollectTaskStatus.RUNNING || newStatus.terminal() ? now : null);
        Instant finished = newStatus.terminal() ? (finishedAt != null ? finishedAt : now) : finishedAt;
        return new CollectTask(id, tenantId, projectId, nodeId, name, method, targets, options, newStatus,
                newPercent, newFailures, createdBy, retryOf, createdAt, now, started, finished, sampling);
    }

    /** 取消后的新实例（终态 cancelled） */
    public CollectTask withCancelled(Instant now) {
        return new CollectTask(id, tenantId, projectId, nodeId, name, method, targets, options,
                CollectTaskStatus.CANCELLED, percent, failures, createdBy, retryOf, createdAt, now,
                startedAt != null ? startedAt : now, now, sampling);
    }
}
