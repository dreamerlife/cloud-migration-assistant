package com.cma.discovery.infra;

import com.cma.discovery.domain.AgentControlRecord;
import com.cma.discovery.domain.AgentHostSupportRepository;
import com.cma.discovery.domain.AgentOsSupport;
import com.cma.discovery.domain.AgentStatus;
import com.cma.discovery.domain.IpAddresses;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Agent 安装主机信息查询与能力回退标记 JDBC 实现（T3-02）。
 */
@Repository
public class JdbcAgentHostSupportRepository implements AgentHostSupportRepository {

    private final JdbcTemplate jdbc;

    public JdbcAgentHostSupportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<KnownHost> findByProject(UUID tenantId, UUID projectId) {
        return jdbc.query(
                "select id, host(ip) as ip_text, hostname, os_name, os_version, agent_fallback,"
                        + " (select array_agg(host(pub)) from unnest(host.public_ips) pub) as public_ips"
                        + " from host where tenant_id = ? and project_id = ?",
                (rs, rowNum) -> new KnownHost(
                        rs.getObject("id", UUID.class),
                        rs.getString("ip_text"),
                        rs.getString("hostname"),
                        rs.getString("os_name"),
                        rs.getString("os_version"),
                        rs.getBoolean("agent_fallback"),
                        readStringArray(rs, "public_ips")),
                tenantId, projectId);
    }

    private static List<String> readStringArray(ResultSet rs, String column) throws SQLException {
        List<String> values = new ArrayList<>();
        Array array = rs.getArray(column);
        if (array == null) {
            return values;
        }
        try {
            Object[] items = (Object[]) array.getArray();
            for (Object item : items) {
                if (item != null && !item.toString().isBlank()) {
                    values.add(item.toString());
                }
            }
        } finally {
            array.free();
        }
        return values;
    }

    @Override
    public int countFallbackHosts(UUID tenantId, UUID projectId, Collection<String> targets) {
        if (targets == null || targets.isEmpty()) {
            return 0;
        }
        Set<String> targetSet = targets.stream()
                .filter(t -> t != null && !t.isBlank())
                .map(t -> t.trim().toLowerCase())
                .collect(Collectors.toSet());
        if (targetSet.isEmpty()) {
            return 0;
        }
        List<KnownHost> hosts = findByProject(tenantId, projectId);
        int count = 0;
        for (KnownHost h : hosts) {
            if (!h.agentFallback()) {
                continue;
            }
            boolean ipMatch = h.ip() != null && targetSet.contains(h.ip().trim().toLowerCase());
            boolean nameMatch = h.hostname() != null && targetSet.contains(h.hostname().trim().toLowerCase());
            boolean publicIpMatch = h.publicIps().stream()
                    .anyMatch(ip -> targetSet.contains(ip.trim().toLowerCase()));
            if (ipMatch || nameMatch || publicIpMatch) {
                count++;
            }
        }
        return count;
    }

    @Override
    public Optional<UUID> findHostIdByTarget(UUID tenantId, UUID projectId, String target) {
        if (target == null || target.isBlank()) {
            return Optional.empty();
        }
        String value = target.trim();
        List<UUID> rows = jdbc.query(
                "select id from host where tenant_id = ? and project_id = ?"
                        + " and (host(ip) = ? or lower(hostname) = lower(?)) limit 1",
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                tenantId, projectId, value, value);
        if (!rows.isEmpty()) {
            return Optional.of(rows.get(0));
        }
        // 公网 IP 目标：回退按云侧公网地址匹配（仅 IP 字面量，避免主机名触发 inet 转换错误）
        if (!IpAddresses.isIpLiteral(value)) {
            return Optional.empty();
        }
        List<UUID> byPublicIp = jdbc.query(
                "select id from host where tenant_id = ? and project_id = ? and public_ips @> array[?::inet]"
                        + " order by updated_at desc, id desc limit 1",
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                tenantId, projectId, IpAddresses.normalizeIp(value));
        return byPublicIp.isEmpty() ? Optional.empty() : Optional.of(byPublicIp.get(0));
    }

    @Override
    public Optional<HostAgentState> findAgentState(UUID tenantId, UUID projectId, UUID hostId) {
        if (hostId == null) {
            return Optional.empty();
        }
        List<HostAgentState> rows = jdbc.query(
                "select agent_status, agent_node_id, case when agent_host_ip::inet = ip"
                        + " or agent_host_ip::inet = any(public_ips) then agent_host_ip end as agent_host_ip from host"
                        + " where tenant_id = ? and project_id = ? and id = ?",
                (rs, rowNum) -> new HostAgentState(rs.getString("agent_status"),
                        rs.getObject("agent_node_id", UUID.class), rs.getString("agent_host_ip")),
                tenantId, projectId, hostId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void recordAgentReport(UUID tenantId, UUID projectId, UUID hostId, UUID nodeId, String hostIp,
                                  Instant collectedAt, Instant at) {
        // 仅有主机名的上报仍更新安装状态，但不能据此推断控制地址。
        boolean routable = nodeId != null && IpAddresses.isIpLiteral(hostIp);
        jdbc.update("update host set agent_status = ?, agent_last_seen_at = ?, agent_node_id = ?,"
                        + " agent_host_ip = ?, agent_reported_at = ?"
                        + " where tenant_id = ? and project_id = ? and id = ?"
                        + " and (agent_reported_at is null or agent_reported_at <= ?)",
                AgentStatus.INSTALLED, Timestamp.from(at), routable ? nodeId : null, routable ? hostIp : null,
                Timestamp.from(collectedAt), tenantId, projectId, hostId, Timestamp.from(collectedAt));
    }

    @Override
    public void recordAgentMetric(UUID tenantId, UUID projectId, UUID hostId, UUID nodeId, String hostIp,
                                  Instant metricAt) {
        if (nodeId == null || !IpAddresses.isIpLiteral(hostIp)) {
            return;
        }
        jdbc.update("update host set agent_node_id = ?, agent_host_ip = ?, agent_reported_at = ?"
                        + " where tenant_id = ? and project_id = ? and id = ? and agent_status = ?"
                        + " and (ip = ?::inet or public_ips @> array[?::inet])"
                        + " and (agent_reported_at is null or agent_reported_at < ?)",
                nodeId, hostIp, Timestamp.from(metricAt), tenantId, projectId, hostId, AgentStatus.INSTALLED,
                hostIp, hostIp, Timestamp.from(metricAt));
    }

    @Override
    public void recordAgentControl(AgentControlRecord request, String status, Instant at) {
        if (!AgentStatus.STOPPED.equals(status) && !AgentStatus.UNINSTALLED.equals(status)) {
            return;
        }
        jdbc.update("update host set agent_status = ?, agent_control_at = ?"
                        + " where tenant_id = ? and project_id = ? and id = ?"
                        + " and agent_node_id = ? and agent_host_ip = ?",
                status, Timestamp.from(at), request.tenantId(), request.projectId(), request.hostId(),
                request.nodeId(), request.hostIp());
    }

    @Override
    public void recordCapabilities(UUID tenantId, UUID projectId, UUID hostId,
                                   String mode, boolean fallback, String fallbackReason) {
        String truncatedReason = fallbackReason != null && fallbackReason.length() > 255
                ? fallbackReason.substring(0, 255) : fallbackReason;
        if (fallback || "poll".equalsIgnoreCase(mode)) {
            jdbc.update(
                    "update host set agent_mode = ?, agent_fallback = true, agent_fallback_reason = ?,"
                            + " flags = case when ? = any(flags) then flags else array_append(flags, ?) end,"
                            + " updated_at = now()"
                            + " where tenant_id = ? and project_id = ? and id = ?",
                    mode, truncatedReason,
                    AgentOsSupport.FLAG_INCOMPLETE_DEPENDENCY, AgentOsSupport.FLAG_INCOMPLETE_DEPENDENCY,
                    tenantId, projectId, hostId);
        } else {
            // 具备完整 eBPF 能力的 Agent 同时覆盖无 eBPF 回退与 Linux 只读权限不足（D-07）
            jdbc.update(
                    "update host set agent_mode = ?, agent_fallback = false, agent_fallback_reason = null,"
                            + " permission_incomplete = false, permission_gap_reason = null,"
                            + " flags = array_remove(flags, ?),"
                            + " updated_at = now()"
                            + " where tenant_id = ? and project_id = ? and id = ?",
                    mode, AgentOsSupport.FLAG_INCOMPLETE_DEPENDENCY, tenantId, projectId, hostId);
        }
    }

    @Override
    public void recordPermissionGap(UUID tenantId, UUID projectId, UUID hostId,
                                    boolean incomplete, String reason) {
        String truncatedReason = reason != null && reason.length() > 255
                ? reason.substring(0, 255) : reason;
        if (incomplete) {
            jdbc.update(
                    "update host set permission_incomplete = true, permission_gap_reason = ?,"
                            + " flags = case when ? = any(flags) then flags else array_append(flags, ?) end,"
                            + " updated_at = now()"
                            + " where tenant_id = ? and project_id = ? and id = ?",
                    truncatedReason,
                    AgentOsSupport.FLAG_INCOMPLETE_DEPENDENCY, AgentOsSupport.FLAG_INCOMPLETE_DEPENDENCY,
                    tenantId, projectId, hostId);
        } else {
            jdbc.update(
                    "update host set permission_incomplete = false, permission_gap_reason = null,"
                            + " flags = case when agent_fallback then flags else array_remove(flags, ?) end,"
                            + " updated_at = now()"
                            + " where tenant_id = ? and project_id = ? and id = ?",
                    AgentOsSupport.FLAG_INCOMPLETE_DEPENDENCY,
                    tenantId, projectId, hostId);
        }
    }
}
