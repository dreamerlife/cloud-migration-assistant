package com.cma.discovery.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 批量下发 Agent 的结果汇总（T3-02，D-03、PRD 3.2.2）。
 */
public record AgentDeployResult(
        UUID deployTaskId,
        UUID agentlessTaskId,
        UUID tokenId,
        Instant tokenExpiresAt,
        List<String> supportedTargets,
        List<SkippedTarget> unsupportedSkipped,
        int unsupportedSkippedCount,
        int agentlessFallbackCount,
        int ebpfFallbackCount) {

    public record SkippedTarget(String target, String osName, String osVersion, String reason) {
    }
}
