package com.cma.platform.audit;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * 审计日志条目。
 *
 * @param actor  操作人（用户标识）
 * @param detail 详情 JSON，缺省为 null
 */
public record AuditLogEntry(UUID id, UUID projectId, String actor, String action, String target, JsonNode detail,
                            Instant createdAt) {

    /** 详情文本，用于导出 CSV */
    String detailText() {
        return detail == null || detail.isNull() ? null : detail.toString();
    }
}
