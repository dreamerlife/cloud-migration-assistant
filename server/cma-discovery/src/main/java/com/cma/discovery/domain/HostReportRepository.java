package com.cma.discovery.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 节点上报的主机与连接落库端口（T2-07 基础落库，T2-08 多来源合并）。
 * 主机按项目内 IP 合并（IP 为空按主机名匹配），字段按来源优先级取值并记录 field_sources，
 * 每次上报的原始结果追加到 host_snapshot。
 */
public interface HostReportRepository {

    /** 写入一台主机的采集结果：按 IP（为空或非 IP 字面量时按主机名）找到或创建 host 并合并字段，追加 host_snapshot；返回主机标识 */
    UUID saveHost(UUID tenantId, UUID projectId, String ip, String hostname, HostSource source, String payloadJson,
                  Instant collectedAt);

    /** 写入一条主机连接：按项目与源 IP 找到源主机，按 (project_id, src_host, dst_ip, dst_port, protocol) 去重合并 */
    void saveConnection(UUID tenantId, UUID projectId, String srcIp, String dstIp, int dstPort, String process,
                        Instant firstSeen, Instant lastSeen, long count, String protocol, List<String> processArgs);
}
