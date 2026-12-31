package com.cma.discovery.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 节点上报的主机与连接落库端口（T2-07 基础落库，T2-08 多来源合并）。
 * 主机按项目内 IP 合并（IP 为空按主机名匹配），云 API 主机优先按 cloud.instance_id 匹配；
 * 字段按来源优先级取值并记录 field_sources，每次上报的原始结果追加到 host_snapshot。
 */
public interface HostReportRepository {

    /** 写入一台主机的采集结果：云 API 按 instance_id 优先匹配，其余按 IP（为空或非 IP 字面量时按主机名）找到或创建 host 并合并字段，追加 host_snapshot；返回主机标识 */
    UUID saveHost(UUID tenantId, UUID projectId, String ip, String hostname, HostSource source, String payloadJson,
                  Instant collectedAt);

    /** 写入一条主机连接：按项目与源 IP 找到源主机，按 (project_id, src_host, dst_ip, dst_port, protocol) 去重合并 */
    void saveConnection(UUID tenantId, UUID projectId, String srcIp, String dstIp, int dstPort, String process,
                        Instant firstSeen, Instant lastSeen, long count, String protocol, List<String> processArgs);

    /** 查询指定厂商/地域下由 cloud_api 写入过的主机及其最近一次云实例标识，用于二次同步清理陈旧主机 */
    List<CloudHostRecord> findCloudHosts(UUID tenantId, UUID projectId, String provider, String region);

    /** 主机是否仍关联其他厂商或地域的云实例快照；关联时不能因当前范围缺失而删除 */
    boolean hasCloudPresenceOutsideScope(UUID tenantId, UUID projectId, UUID hostId, String provider, String region);

    /**
     * 删除主机及其全部关联数据（快照、资源派生数据、评估/调整/风险/采样及 Agent 控制记录），
     * 同时写入短期删除墓碑，屏蔽在途或残留 Agent 上报重新创建主机。
     */
    void deleteHost(UUID tenantId, UUID projectId, UUID hostId);

    /** 指定 IP 或主机名是否命中未过期的删除墓碑，用于忽略残留 Agent 上报 */
    boolean isDeletionTombstoned(UUID tenantId, UUID projectId, String ip, String hostname, Instant at);

    /** 云 API 主机清理所需的最小信息：主机标识、IP 与最近一次云实例标识 */
    record CloudHostRecord(UUID hostId, String ip, String instanceId) {
    }
}
