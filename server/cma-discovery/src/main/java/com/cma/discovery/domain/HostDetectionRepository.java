package com.cma.discovery.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 主机中间件/数据库识别结果与角色落库端口（T2-09）：读取 host_snapshot 供识别，
 * 识别结果写入 host_middleware 并更新 host.roles。
 */
public interface HostDetectionRepository {

    boolean hostExists(UUID tenantId, UUID projectId, UUID hostId);

    /** 按来源优先级（agent > ssh/winrm > cloud_api > import）、同来源按采集时间倒序返回快照 payload 文本 */
    List<String> findPayloadsByPriority(UUID tenantId, UUID projectId, UUID hostId);

    /** 用本次识别结果替换主机中间件记录并更新 host.roles */
    void replace(UUID tenantId, UUID projectId, UUID hostId, List<HostRole> roles,
                 List<MiddlewareDetection> middleware, Instant detectedAt);
}
