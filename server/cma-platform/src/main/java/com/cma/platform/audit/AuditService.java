package com.cma.platform.audit;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * 审计日志写入（PRD 第 4 章、D-11）：只追加，保留 ≥ 180 天。
 * 常规调用从请求上下文取租户与操作人；登录等发生在租户上下文建立之前的操作显式传入。
 */
public interface AuditService {

    /** 记录与具体项目无关的操作（如登录），租户与操作人取自请求上下文 */
    void record(String action, String target, Map<String, Object> detail);

    /** 记录项目内操作，供按项目查询与导出，租户与操作人取自请求上下文 */
    void record(UUID projectId, String action, String target, Map<String, Object> detail);

    /** 显式指定租户与操作人（登录、接受邀请等尚无租户上下文的场景）；projectId 可为空 */
    void record(UUID tenantId, UUID actor, UUID projectId, String action, String target, Map<String, Object> detail);

    /** 显式指定租户、操作人与发生时间（节点上报的采集命令审计按命令执行时间落库，T2-02） */
    void recordAt(UUID tenantId, UUID actor, UUID projectId, String action, String target,
                  Map<String, Object> detail, Instant at);
}
