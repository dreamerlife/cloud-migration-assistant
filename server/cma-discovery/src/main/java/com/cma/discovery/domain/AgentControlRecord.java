package com.cma.discovery.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Agent 远程控制指令记录（B-04，D-03）：控制台生成的指令标识、目标主机、动作与有效期，
 * 以及 Agent 回传的执行结果。status 仅保存 issued / completed / failed；
 * 超过 expiresAt 仍为 issued 时对外按 expired 返回。
 */
public record AgentControlRecord(
        UUID id,
        UUID tenantId,
        UUID projectId,
        UUID hostId,
        UUID nodeId,
        String hostIp,
        String action,
        String status,
        String error,
        UUID requestedBy,
        Instant issuedAt,
        Instant expiresAt,
        Instant completedAt) {

    public static final String STATUS_ISSUED = "issued";
    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_FAILED = "failed";
    public static final String STATUS_EXPIRED = "expired";

    private static final int MAX_ERROR_LENGTH = 255;

    public AgentControlRecord {
        if (status == null || status.isBlank()) {
            status = STATUS_ISSUED;
        }
        error = truncate(error);
    }

    public static String truncate(String error) {
        if (error == null) {
            return null;
        }
        String trimmed = error.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= MAX_ERROR_LENGTH ? trimmed : trimmed.substring(0, MAX_ERROR_LENGTH);
    }
}