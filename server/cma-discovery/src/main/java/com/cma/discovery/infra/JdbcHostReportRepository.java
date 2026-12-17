package com.cma.discovery.infra;

import com.cma.common.Ids;
import com.cma.discovery.domain.HostReportRepository;
import com.cma.discovery.domain.IpAddresses;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 节点上报的主机与连接基础落库（T2-07）。host / host_snapshot / connection 启用并强制行级安全，
 * 所有语句显式带 tenant_id；多来源合并、字段来源与优先级由 T2-08 在此基础上升级。
 */
@Repository
public class JdbcHostReportRepository implements HostReportRepository {

    private static final int MAX_HOSTNAME_LENGTH = 255;
    private static final int MAX_SOURCE_LENGTH = 16;
    private static final int MAX_PROCESS_LENGTH = 128;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public JdbcHostReportRepository(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public void saveHost(UUID tenantId, UUID projectId, String ip, String hostname, String source,
                         String payloadJson, Instant collectedAt) {
        String normalizedIp = normalizeIp(ip);
        String normalizedHostname = blankToNull(hostname);
        if (normalizedIp == null && normalizedHostname == null) {
            return;
        }
        String normalizedSource = normalizeSource(source);
        Instant at = collectedAt == null ? clock.instant() : collectedAt;
        String payload = payloadJson == null || payloadJson.isBlank() ? "{}" : payloadJson;

        UUID hostId;
        if (normalizedIp != null) {
            List<UUID> ids = jdbc.query(
                    "insert into host (id, tenant_id, project_id, ip, hostname, sources, updated_at)"
                            + " values (?, ?, ?, ?::inet, ?, array[?::varchar(16)], now())"
                            + " on conflict (project_id, ip) do update"
                            + " set hostname = coalesce(excluded.hostname, host.hostname),"
                            + " sources = (select coalesce(array_agg(distinct s), '{}'::varchar(16)[])"
                            + " from unnest(host.sources || excluded.sources) s), updated_at = now()"
                            + " returning id",
                    (rs, rowNum) -> rs.getObject(1, UUID.class),
                    Ids.uuidv7(), tenantId, projectId, normalizedIp,
                    truncate(normalizedHostname, MAX_HOSTNAME_LENGTH), normalizedSource);
            hostId = ids.get(0);
        } else {
            List<UUID> existing = jdbc.query(
                    "select id from host where tenant_id = ? and project_id = ? and hostname = ?"
                            + " order by updated_at desc limit 1",
                    (rs, rowNum) -> rs.getObject(1, UUID.class),
                    tenantId, projectId, truncate(normalizedHostname, MAX_HOSTNAME_LENGTH));
            if (existing.isEmpty()) {
                hostId = Ids.uuidv7();
                jdbc.update("insert into host (id, tenant_id, project_id, hostname, sources, updated_at)"
                                + " values (?, ?, ?, ?, array[?::varchar(16)], now())",
                        hostId, tenantId, projectId, truncate(normalizedHostname, MAX_HOSTNAME_LENGTH),
                        normalizedSource);
            } else {
                hostId = existing.get(0);
                jdbc.update("update host set sources = (select coalesce(array_agg(distinct s), '{}'::varchar(16)[])"
                                + " from unnest(sources || array[?::varchar(16)]) s), updated_at = now()"
                                + " where id = ? and tenant_id = ?",
                        normalizedSource, hostId, tenantId);
            }
        }
        jdbc.update("insert into host_snapshot (id, tenant_id, host_id, source, collected_at, payload)"
                        + " values (?, ?, ?, ?, ?, ?::jsonb)",
                Ids.uuidv7(), tenantId, hostId, normalizedSource, Timestamp.from(at), payload);
    }

    @Override
    public void saveConnection(UUID tenantId, UUID projectId, String srcIp, String dstIp, int dstPort,
                               String process, Instant firstSeen, Instant lastSeen, long count) {
        String normalizedSrc = normalizeIp(srcIp);
        String normalizedDst = normalizeIp(dstIp);
        if (normalizedSrc == null || normalizedDst == null || dstPort < 1 || dstPort > 65535) {
            return;
        }
        List<UUID> hosts = jdbc.query(
                "select id from host where tenant_id = ? and project_id = ? and ip = ?::inet"
                        + " order by updated_at desc limit 1",
                (rs, rowNum) -> rs.getObject(1, UUID.class),
                tenantId, projectId, normalizedSrc);
        if (hosts.isEmpty()) {
            return;
        }
        Instant now = clock.instant();
        Instant first = firstSeen == null ? now : firstSeen;
        Instant last = lastSeen == null ? first : lastSeen;
        if (first.isAfter(last)) {
            Instant swap = first;
            first = last;
            last = swap;
        }
        jdbc.update("insert into connection (id, tenant_id, project_id, src_host, dst_ip, dst_port, process,"
                        + " first_seen, last_seen, count) values (?, ?, ?, ?, ?::inet, ?, ?, ?, ?, ?)"
                        + " on conflict (project_id, src_host, dst_ip, dst_port) do update"
                        + " set process = coalesce(excluded.process, connection.process),"
                        + " first_seen = least(connection.first_seen, excluded.first_seen),"
                        + " last_seen = greatest(connection.last_seen, excluded.last_seen),"
                        + " count = connection.count + excluded.count",
                Ids.uuidv7(), tenantId, projectId, hosts.get(0), normalizedDst, dstPort,
                truncate(blankToNull(process), MAX_PROCESS_LENGTH), Timestamp.from(first), Timestamp.from(last),
                Math.max(0, count));
    }

    private static String normalizeIp(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return IpAddresses.isIpLiteral(trimmed) ? IpAddresses.normalizeIp(trimmed) : null;
    }

    private static String normalizeSource(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            return "unknown";
        }
        return truncate(trimmed, MAX_SOURCE_LENGTH);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
