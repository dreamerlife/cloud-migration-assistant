package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.ProjectStatus;
import com.cma.common.ProjectStatusResolver;
import com.cma.node.v1.AuditEntry;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeReportHandler;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 节点上报的采集命令审计（AuditBatch，T2-02、D-11）：每条命令写入 audit_log，
 * 动作 COLLECT_COMMAND，操作人取任务发起人（无法解析时退回节点标识），时间为命令执行时间。
 * 归档项目的上报在此拒绝（40302，T2-07）。
 */
@Component
public class AuditBatchHandler implements NodeReportHandler {

    private static final int MAX_TARGET_LENGTH = 255;

    private final AuditService auditService;
    private final ProjectStatusResolver statusResolver;
    private final Clock clock;

    public AuditBatchHandler(AuditService auditService, ProjectStatusResolver statusResolver, Clock clock) {
        this.auditService = auditService;
        this.statusResolver = statusResolver;
        this.clock = clock;
    }

    @Override
    public boolean supports(NodeMessage.BodyCase body) {
        return body == NodeMessage.BodyCase.AUDIT_BATCH;
    }

    @Override
    public void handle(NodeRecord node, NodeMessage message) {
        if (!message.hasAuditBatch()) {
            return;
        }
        requireWritable(node.projectId());
        for (AuditEntry entry : message.getAuditBatch().getItemsList()) {
            if (entry.getCommand().isBlank()) {
                continue;
            }
            Instant at = entry.getTs() > 0 ? Instant.ofEpochSecond(entry.getTs()) : clock.instant();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("command", entry.getCommand());
            detail.put("result", entry.getResult());
            detail.put("host", entry.getHost());
            detail.put("nodeId", node.id().toString());
            if (!entry.getTaskId().isBlank()) {
                detail.put("taskId", entry.getTaskId());
            }
            if (!entry.getSamplingId().isBlank()) {
                detail.put("samplingId", entry.getSamplingId());
            }
            if (entry.getTs() > 0) {
                detail.put("ts", entry.getTs());
            }
            auditService.recordAt(node.tenantId(), actorOf(entry.getOperator(), node.id()), node.projectId(),
                    AuditActions.COLLECT_COMMAND, truncate(entry.getHost()), detail, at);
        }
    }

    private void requireWritable(UUID projectId) {
        ProjectStatus status = statusResolver.resolve(projectId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "项目不存在"));
        if (status == ProjectStatus.ARCHIVED) {
            throw new BizException(ErrorCode.PROJECT_ARCHIVED);
        }
    }

    private static UUID actorOf(String operator, UUID fallback) {
        if (operator != null && !operator.isBlank()) {
            try {
                return UUID.fromString(operator.trim());
            } catch (IllegalArgumentException ignored) {
                // 非用户标识时退回节点标识，保证命令仍可追溯
            }
        }
        return fallback;
    }

    private static String truncate(String target) {
        if (target == null) {
            return null;
        }
        return target.length() <= MAX_TARGET_LENGTH ? target : target.substring(0, MAX_TARGET_LENGTH);
    }
}
