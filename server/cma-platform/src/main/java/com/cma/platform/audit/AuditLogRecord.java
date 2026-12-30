package com.cma.platform.audit;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * 审计日志展示记录：保留原始记录用于追溯，同时给出产品级中文展示字段。
 *
 * @param actionLabel   操作名称
 * @param actorLabel    操作人显示名（用户姓名或节点名称）
 * @param targetLabel   操作对象显示名
 * @param detailSummary 详情的中文摘要
 */
public record AuditLogRecord(UUID id, UUID projectId, Instant createdAt,
                             String action, String actionLabel,
                             String actor, String actorLabel,
                             String target, String targetLabel,
                             JsonNode detail, String detailSummary) {
}