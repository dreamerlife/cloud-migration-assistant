package com.cma.discovery.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * 节点上报的主机与连接落库端口（T2-07 基础落库；T2-08 在 host/host_snapshot 上做多来源合并与字段来源）。
 */
public interface HostReportRepository {

    /** 写入一台主机的采集结果：按 IP（为空或非 IP 字面量时按主机名）找到或创建 host，并追加 host_snapshot */
    void saveHost(UUID tenantId, UUID projectId, String ip, String hostname, String source, String payloadJson,
                  Instant collectedAt);

    /** 写入一条主机连接：按项目与源 IP 找到源主机，按 (project_id, src_host, dst_ip, dst_port) 去重合并 */
    void saveConnection(UUID tenantId, UUID projectId, String srcIp, String dstIp, int dstPort, String process,
                        Instant firstSeen, Instant lastSeen, long count);
}
