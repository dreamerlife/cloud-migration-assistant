package com.cma.discovery.infra;

import com.cma.common.Ids;
import com.cma.discovery.domain.Host;
import com.cma.discovery.domain.HostFields;
import com.cma.discovery.domain.HostMerger;
import com.cma.discovery.domain.HostPayload;
import com.cma.discovery.domain.HostReportRepository;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.IpAddresses;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 节点上报的主机与连接落库（T2-07 基础落库，T2-08 多来源合并）。
 * host / host_snapshot / connection 启用并强制行级安全，所有语句显式带 tenant_id；
 * 主机按项目内 IP 合并（IP 为空按主机名匹配），合并规则见 {@link HostMerger}，
 * 每个来源的原始结果追加到 host_snapshot。
 */
@Repository
public class JdbcHostReportRepository implements HostReportRepository {

    private static final Logger log = LoggerFactory.getLogger(JdbcHostReportRepository.class);

    private static final int MAX_PROCESS_LENGTH = 128;
    private static final Duration DELETION_TOMBSTONE_TTL = Duration.ofDays(7);
    private static final String HOST_SELECT = "select id, host(ip) as ip, hostname, os_name, os_version, vcpu,"
            + " mem_gb, sources, field_sources::text as field_sources,"
            + " (select array_agg(host(pub)) from unnest(host.public_ips) pub) as public_ips from host";
    private static final String HOST_INSERT = "insert into host (id, tenant_id, project_id, ip, hostname, os_name,"
            + " os_version, vcpu, mem_gb, sources, field_sources, public_ips, updated_at)"
            + " values (?, ?, ?, nullif(?, '')::inet, ?, ?, ?, ?, ?, ?::varchar(16)[], ?::jsonb, ?::inet[], now())"
            + " on conflict do nothing";
    private static final String HOST_UPDATE = "update host set ip = nullif(?, '')::inet, hostname = ?, os_name = ?,"
            + " os_version = ?, vcpu = ?, mem_gb = ?, sources = ?::varchar(16)[], field_sources = ?::jsonb,"
            + " public_ips = ?::inet[], updated_at = now() where id = ? and tenant_id = ?";
    private static final String SNAPSHOT_INSERT = "insert into host_snapshot (id, tenant_id, host_id, source,"
            + " collected_at, payload) values (?, ?, ?, ?, ?, ?::jsonb)";

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ObjectMapper mapper;

    public JdbcHostReportRepository(JdbcTemplate jdbc, Clock clock, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.mapper = mapper;
    }

    @Override
    public UUID saveHost(UUID tenantId, UUID projectId, String ip, String hostname, HostSource source,
                         String payloadJson, Instant collectedAt) {
        if (source == null) {
            return null;
        }
        String normalizedIp = normalizeIp(ip);
        HostFields fields = HostPayload.parse(payloadJson, hostname, mapper);
        if (normalizedIp == null && fields.hostname() == null) {
            return null;
        }
        Instant at = collectedAt == null ? clock.instant() : collectedAt;
        String payload = payloadJson == null || payloadJson.isBlank() ? "{}" : payloadJson;
        if (source == HostSource.AGENT) {
            Instant now = clock.instant();
            List<String> keys = identityKeys(normalizedIp, fields.hostname(), null);
            lockTombstoneKeys(tenantId, projectId, keys);
            if (isDeletionTombstoned(tenantId, projectId, keys, now)) {
                renewDeletionTombstones(tenantId, projectId, keys, now);
                log.info("ignore agent report for cloud-deleted host {} ({})", fields.hostname(), normalizedIp);
                return null;
            }
        }
        HostPayload.CloudIdentity cloudIdentity = source == HostSource.CLOUD_API
                ? HostPayload.parseCloudIdentity(payload, mapper) : null;
        List<String> publicIps = source == HostSource.CLOUD_API
                ? HostPayload.parsePublicIps(payload, mapper) : null;
        UUID hostId = upsertHost(tenantId, projectId, normalizedIp, fields, source, cloudIdentity, publicIps);
        jdbc.update(SNAPSHOT_INSERT, Ids.uuidv7(), tenantId, hostId, source.code(), Timestamp.from(at), payload);
        if (source == HostSource.CLOUD_API) {
            clearDeletionTombstones(tenantId, projectId, identityKeys(normalizedIp, fields.hostname(), publicIps));
        }
        return hostId;
    }

    /**
     * 找到或创建主机并按优先级合并字段；云 API 主机优先按 cloud.instance_id 匹配已有主机（允许 IP/主机名等
     * 字段刷新），未命中时按 IP 精确 → 云侧公网地址（public_ips）→ 主机名回退匹配；公网地址命中时
     * 私网 IP 保持主机身份（候选 IP 置空）；插入遇到并发唯一冲突时重查已有主机再合并。
     */
    private UUID upsertHost(UUID tenantId, UUID projectId, String normalizedIp, HostFields fields,
                            HostSource source, HostPayload.CloudIdentity cloudIdentity, List<String> publicIps) {
        for (int attempt = 0; attempt < 2; attempt++) {
            Host existing = null;
            boolean matchedViaPublicIp = false;
            if (cloudIdentity != null) {
                existing = findExistingByCloudIdentity(tenantId, projectId, cloudIdentity, normalizedIp);
            }
            if (existing == null && normalizedIp != null) {
                existing = findExistingByIp(tenantId, projectId, normalizedIp);
            }
            if (existing == null && normalizedIp != null) {
                existing = findExistingByPublicIp(tenantId, projectId, normalizedIp);
                matchedViaPublicIp = existing != null;
            }
            if (existing == null) {
                existing = findExistingByHostname(tenantId, projectId, normalizedIp, fields.hostname());
            }
            // 公网地址命中：公网 IP 仅作辅助匹配，私网 IP 保持主机身份，避免高优先级来源覆盖 host.ip
            String candidateIp = matchedViaPublicIp ? null : normalizedIp;
            HostMerger.Merged merged = HostMerger.merge(existing, source,
                    new HostMerger.Candidate(candidateIp, fields, publicIps));
            if (existing != null && merged.ip() != null && !merged.ip().equals(existing.ip())
                    && ipOwnedByOtherHost(tenantId, projectId, merged.ip(), existing.id())) {
                // 目标 IP 已被项目内其他主机占用：保留原 IP，避免命中唯一约束 (project_id, ip) 导致整批上报回滚
                log.warn("host {} keeps ip {} because target ip belongs to another host",
                        existing.id(), existing.ip());
                merged = keepExistingIp(merged, existing);
            }
            if (existing != null) {
                jdbc.update(HOST_UPDATE, nullToEmpty(merged.ip()), merged.hostname(), merged.osName(),
                        merged.osVersion(), merged.vcpu(), merged.memGb(), sourceArray(merged.sources()),
                        fieldSourcesJson(merged.fieldSources()), publicIpsArray(merged.publicIps()),
                        existing.id(), tenantId);
                return existing.id();
            }
            UUID id = Ids.uuidv7();
            int inserted = jdbc.update(HOST_INSERT, id, tenantId, projectId, nullToEmpty(merged.ip()),
                    merged.hostname(), merged.osName(), merged.osVersion(), merged.vcpu(), merged.memGb(),
                    sourceArray(merged.sources()), fieldSourcesJson(merged.fieldSources()),
                    publicIpsArray(merged.publicIps()));
            if (inserted > 0) {
                return id;
            }
        }
        throw new IllegalStateException("failed to merge host after concurrent insert");
    }

    private boolean ipOwnedByOtherHost(UUID tenantId, UUID projectId, String ip, UUID excludeHostId) {
        Integer count = jdbc.queryForObject(
                "select count(*) from host where tenant_id = ? and project_id = ? and ip = ?::inet and id <> ?",
                Integer.class, tenantId, projectId, ip, excludeHostId);
        return count != null && count > 0;
    }

    private static HostMerger.Merged keepExistingIp(HostMerger.Merged merged, Host existing) {
        Map<String, String> fieldSources = new LinkedHashMap<>(merged.fieldSources());
        String previousSource = existing.fieldSources().get(HostMerger.FIELD_IP);
        if (previousSource == null) {
            fieldSources.remove(HostMerger.FIELD_IP);
        } else {
            fieldSources.put(HostMerger.FIELD_IP, previousSource);
        }
        return new HostMerger.Merged(existing.ip(), merged.hostname(), merged.osName(), merged.osVersion(),
                merged.vcpu(), merged.memGb(), merged.sources(), Collections.unmodifiableMap(fieldSources),
                merged.publicIps());
    }

    private Host findExistingByCloudIdentity(UUID tenantId, UUID projectId, HostPayload.CloudIdentity identity,
                                             String normalizedIp) {
        List<Host> matches = jdbc.query(HOST_SELECT
                        + " where tenant_id = ? and project_id = ? and exists ("
                        + " select 1 from host_snapshot hs where hs.tenant_id = host.tenant_id"
                        + " and hs.host_id = host.id and hs.source = 'cloud_api'"
                        + " and hs.payload->'cloud'->>'provider' = ?"
                        + " and hs.payload->'cloud'->>'region' = ?"
                        + " and hs.payload->'cloud'->>'instance_id' = ?)"
                        + " order by case when ip = nullif(?, '')::inet then 0 else 1 end,"
                        + " updated_at desc, id desc limit 1",
                (rs, rowNum) -> mapHost(rs, tenantId, projectId),
                tenantId, projectId, identity.provider(), identity.region(), identity.instanceId(),
                nullToEmpty(normalizedIp));
        return matches.isEmpty() ? null : matches.get(0);
    }

    private Host findExistingByIp(UUID tenantId, UUID projectId, String normalizedIp) {
        List<Host> byIp = jdbc.query(HOST_SELECT + " where tenant_id = ? and project_id = ? and ip = ?::inet",
                (rs, rowNum) -> mapHost(rs, tenantId, projectId), tenantId, projectId, normalizedIp);
        return byIp.isEmpty() ? null : byIp.get(0);
    }

    /** 云侧公网地址辅助匹配：同一公网 IP 挂多台主机（EIP 迁移中间态）时取最近更新的一台并告警。 */
    private Host findExistingByPublicIp(UUID tenantId, UUID projectId, String normalizedIp) {
        List<Host> matches = jdbc.query(HOST_SELECT + " where tenant_id = ? and project_id = ?"
                        + " and public_ips @> array[?::inet] order by updated_at desc, id desc limit 2",
                (rs, rowNum) -> mapHost(rs, tenantId, projectId), tenantId, projectId, normalizedIp);
        if (matches.isEmpty()) {
            return null;
        }
        if (matches.size() > 1) {
            log.warn("public ip {} belongs to multiple hosts in project {}, picking the most recently updated {}",
                    normalizedIp, projectId, matches.get(0).id());
        }
        return matches.get(0);
    }

    private Host findExistingByHostname(UUID tenantId, UUID projectId, String normalizedIp,
                                        String normalizedHostname) {
        if (normalizedHostname == null) {
            return null;
        }
        if (normalizedIp != null) {
            // 带 IP 的采集记录：若此前仅有按主机名入库（IP 为空，如导入清单）的同名主机，则补齐 IP 合并
            List<Host> byName = jdbc.query(HOST_SELECT + " where tenant_id = ? and project_id = ? and ip is null"
                            + " and lower(hostname) = ? order by updated_at desc limit 1",
                    (rs, rowNum) -> mapHost(rs, tenantId, projectId), tenantId, projectId, normalizedHostname);
            return byName.isEmpty() ? null : byName.get(0);
        }
        List<Host> byName = jdbc.query(HOST_SELECT + " where tenant_id = ? and project_id = ?"
                        + " and lower(hostname) = ? order by updated_at desc limit 1",
                (rs, rowNum) -> mapHost(rs, tenantId, projectId), tenantId, projectId, normalizedHostname);
        return byName.isEmpty() ? null : byName.get(0);
    }

    private Host mapHost(ResultSet rs, UUID tenantId, UUID projectId) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        String ip = rs.getString("ip");
        String hostname = rs.getString("hostname");
        String osName = rs.getString("os_name");
        String osVersion = rs.getString("os_version");
        Integer vcpu = (Integer) rs.getObject("vcpu");
        Integer memGb = (Integer) rs.getObject("mem_gb");
        List<HostSource> sources = readSources(rs);
        Map<String, String> fieldSources = parseFieldSources(rs.getString("field_sources"));
        List<String> publicIps = readPublicIps(rs);
        return new Host(id, tenantId, projectId, ip, hostname, osName, osVersion, vcpu, memGb, sources,
                fieldSources, publicIps);
    }

    private static List<String> readPublicIps(ResultSet rs) throws SQLException {
        List<String> ips = new ArrayList<>();
        Array array = rs.getArray("public_ips");
        if (array != null) {
            try {
                Object[] values = (Object[]) array.getArray();
                for (Object value : values) {
                    if (value != null && !value.toString().isBlank()) {
                        ips.add(value.toString());
                    }
                }
            } finally {
                array.free();
            }
        }
        return ips;
    }

    private static List<HostSource> readSources(ResultSet rs) throws SQLException {
        List<HostSource> sources = new ArrayList<>();
        Array array = rs.getArray("sources");
        if (array != null) {
            try {
                Object[] values = (Object[]) array.getArray();
                for (Object value : values) {
                    HostSource.parse(value == null ? null : value.toString()).ifPresent(sources::add);
                }
            } finally {
                array.free();
            }
        }
        return sources;
    }

    @Override
    public void saveConnection(UUID tenantId, UUID projectId, String srcIp, String dstIp, int dstPort,
                               String process, Instant firstSeen, Instant lastSeen, long count,
                               String protocol, List<String> processArgs) {
        String normalizedSrc = normalizeIp(srcIp);
        String normalizedDst = normalizeIp(dstIp);
        if (normalizedSrc == null || normalizedDst == null || dstPort < 1 || dstPort > 65535) {
            return;
        }
        List<UUID> hosts = jdbc.query(
                "select id from host where tenant_id = ? and project_id = ?"
                        + " and (ip = ?::inet or public_ips @> array[?::inet])"
                        + " order by updated_at desc limit 1",
                (rs, rowNum) -> rs.getObject(1, UUID.class),
                tenantId, projectId, normalizedSrc, normalizedSrc);
        if (hosts.isEmpty()) {
            return;
        }
        String normalizedProtocol = normalizeProtocol(protocol);
        String argsJson = processArgsJson(processArgs);
        Instant now = clock.instant();
        Instant first = firstSeen == null ? now : firstSeen;
        Instant last = lastSeen == null ? first : lastSeen;
        if (first.isAfter(last)) {
            Instant swap = first;
            first = last;
            last = swap;
        }
        jdbc.update("insert into connection (id, tenant_id, project_id, src_host, dst_ip, dst_port, process,"
                        + " protocol, process_args, first_seen, last_seen, count)"
                        + " values (?, ?, ?, ?, ?::inet, ?, ?, ?, ?::jsonb, ?, ?, ?)"
                        + " on conflict (project_id, src_host, dst_ip, dst_port, protocol) do update"
                        + " set process = coalesce(excluded.process, connection.process),"
                        + " process_args = case when jsonb_array_length(excluded.process_args) > 0"
                        + " then excluded.process_args else connection.process_args end,"
                        + " first_seen = least(connection.first_seen, excluded.first_seen),"
                        + " last_seen = greatest(connection.last_seen, excluded.last_seen),"
                        + " count = connection.count + excluded.count",
                Ids.uuidv7(), tenantId, projectId, hosts.get(0), normalizedDst, dstPort,
                truncate(blankToNull(process), MAX_PROCESS_LENGTH), normalizedProtocol, argsJson,
                Timestamp.from(first), Timestamp.from(last), Math.max(0, count));
    }

    @Override
    public List<CloudHostRecord> findCloudHosts(UUID tenantId, UUID projectId, String provider, String region) {
        return jdbc.query("select h.id, host(h.ip) as ip,"
                        + " (select hs.payload->'cloud'->>'instance_id' from host_snapshot hs"
                        + " where hs.tenant_id = h.tenant_id and hs.host_id = h.id and hs.source = 'cloud_api'"
                        + " and hs.payload->'cloud'->>'provider' = ? and hs.payload->'cloud'->>'region' = ?"
                        + " and nullif(hs.payload->'cloud'->>'instance_id', '') is not null"
                        + " order by hs.collected_at desc, hs.id desc limit 1) as instance_id"
                        + " from host h where h.tenant_id = ? and h.project_id = ?"
                        + " and exists (select 1 from host_snapshot hs where hs.tenant_id = h.tenant_id"
                        + " and hs.host_id = h.id and hs.source = 'cloud_api'"
                        + " and hs.payload->'cloud'->>'provider' = ? and hs.payload->'cloud'->>'region' = ?)"
                        + " order by h.updated_at desc, h.id desc",
                (rs, rowNum) -> new CloudHostRecord(
                        rs.getObject("id", UUID.class),
                        rs.getString("ip"),
                        blankToNull(rs.getString("instance_id"))),
                provider, region, tenantId, projectId, provider, region);
    }

    @Override
    public boolean hasCloudPresenceOutsideScope(UUID tenantId, UUID projectId, UUID hostId,
                                                String provider, String region) {
        List<Boolean> outside = jdbc.query(
                "select (coalesce(hs.payload->'cloud'->>'provider', '') <> ?"
                        + " or coalesce(hs.payload->'cloud'->>'region', '') <> ?) as outside"
                        + " from host_snapshot hs join host h on h.tenant_id = hs.tenant_id"
                        + " and h.id = hs.host_id and h.project_id = ?"
                        + " where hs.tenant_id = ? and hs.host_id = ? and hs.source = 'cloud_api'"
                        + " and nullif(hs.payload->'cloud'->>'instance_id', '') is not null"
                        + " order by hs.collected_at desc, hs.id desc limit 1",
                (rs, rowNum) -> rs.getBoolean(1), provider, region, projectId, tenantId, hostId);
        return !outside.isEmpty() && Boolean.TRUE.equals(outside.get(0));
    }

    @Override
    public void deleteHost(UUID tenantId, UUID projectId, UUID hostId) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(DELETION_TOMBSTONE_TTL);
        List<String> identifiers = tombstoneIdentifiers(tenantId, projectId, hostId);
        lockTombstoneKeys(tenantId, projectId, identifiers);
        jdbc.update("delete from host_deletion_tombstone where tenant_id = ? and project_id = ? and expires_at <= ?",
                tenantId, projectId, Timestamp.from(now));
        for (String identifier : identifiers) {
            jdbc.update("insert into host_deletion_tombstone (id, tenant_id, project_id, identifier,"
                            + " deleted_at, expires_at) values (?, ?, ?, ?, ?, ?)"
                            + " on conflict (tenant_id, project_id, identifier) do update"
                            + " set deleted_at = excluded.deleted_at, expires_at = excluded.expires_at",
                    Ids.uuidv7(), tenantId, projectId, identifier, Timestamp.from(now), Timestamp.from(expiresAt));
        }
        jdbc.update("delete from host_snapshot where tenant_id = ? and host_id = ?", tenantId, hostId);
        jdbc.update("delete from host_middleware where tenant_id = ? and project_id = ? and host_id = ?",
                tenantId, projectId, hostId);
        jdbc.update("delete from metric_gap where tenant_id = ? and project_id = ? and host_id = ?",
                tenantId, projectId, hostId);
        jdbc.update("delete from agent_control_request where tenant_id = ? and project_id = ? and host_id = ?",
                tenantId, projectId, hostId);
        jdbc.update("delete from perf_sampling_binding where tenant_id = ? and project_id = ? and host_id = ?",
                tenantId, projectId, hostId);
        jdbc.update("delete from perf_sampling where tenant_id = ? and project_id = ? and host_id = ?",
                tenantId, projectId, hostId);
        jdbc.update("delete from assessment_auto where tenant_id = ? and host_id = ?", tenantId, hostId);
        jdbc.update("delete from assessment_override where tenant_id = ? and host_id = ?", tenantId, hostId);
        jdbc.update("delete from inventory_adjustment where tenant_id = ? and project_id = ? and host_id = ?",
                tenantId, projectId, hostId);
        jdbc.update("delete from risk where tenant_id = ? and project_id = ? and target_id = ?",
                tenantId, projectId, hostId);
        jdbc.update("delete from connection where tenant_id = ? and project_id = ? and src_host = ?",
                tenantId, projectId, hostId);
        jdbc.update("delete from metric_1m where tenant_id = ? and host_id = ?", tenantId, hostId);
        jdbc.update("delete from metric_stat where tenant_id = ? and host_id = ?", tenantId, hostId);
        jdbc.update("delete from host where tenant_id = ? and project_id = ? and id = ?",
                tenantId, projectId, hostId);
    }

    private boolean isDeletionTombstoned(UUID tenantId, UUID projectId, List<String> identifiers, Instant at) {
        if (identifiers.isEmpty()) {
            return false;
        }
        StringBuilder sql = new StringBuilder("select exists (select 1 from host_deletion_tombstone")
                .append(" where tenant_id = ? and project_id = ? and expires_at > ? and identifier in (");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        args.add(Timestamp.from(at == null ? clock.instant() : at));
        appendPlaceholders(sql, identifiers.size());
        sql.append("))");
        args.addAll(identifiers);
        return Boolean.TRUE.equals(jdbc.queryForObject(sql.toString(), Boolean.class, args.toArray()));
    }

    /** 命中墓碑的残留 Agent 上报会滑动续期，避免持续上报的主机在 7 天后重新出现 */
    private void renewDeletionTombstones(UUID tenantId, UUID projectId, List<String> identifiers, Instant now) {
        if (identifiers.isEmpty()) {
            return;
        }
        StringBuilder sql = new StringBuilder("update host_deletion_tombstone set expires_at = ?")
                .append(" where tenant_id = ? and project_id = ? and expires_at > ? and identifier in (");
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.from(now.plus(DELETION_TOMBSTONE_TTL)));
        args.add(tenantId);
        args.add(projectId);
        args.add(Timestamp.from(now));
        appendPlaceholders(sql, identifiers.size());
        sql.append(')');
        args.addAll(identifiers);
        jdbc.update(sql.toString(), args.toArray());
    }

    /** 按排序后的标识加事务级咨询锁，串行化同一主机标识的删除与 Agent 上报，避免在途上报穿透墓碑 */
    private void lockTombstoneKeys(UUID tenantId, UUID projectId, List<String> identifiers) {
        if (identifiers.isEmpty()) {
            return;
        }
        List<String> sorted = new ArrayList<>(new LinkedHashSet<>(identifiers));
        Collections.sort(sorted);
        for (String identifier : sorted) {
            String lockKey = tenantId + ":" + projectId + ":" + identifier;
            jdbc.execute((ConnectionCallback<Void>) connection -> {
                try (PreparedStatement statement = connection.prepareStatement(
                        "select pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                    statement.setString(1, lockKey);
                    statement.execute();
                }
                return null;
            });
        }
    }

    private static String normalizeProtocol(String protocol) {
        String value = protocol == null ? "" : protocol.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (value) {
            case "udp", "udp6" -> "udp";
            case "tcp" -> "tcp";
            default -> "tcp";
        };
    }

    private String processArgsJson(List<String> processArgs) {
        if (processArgs == null || processArgs.isEmpty()) {
            return "[]";
        }
        List<String> bounded = new ArrayList<>();
        for (String arg : processArgs) {
            if (arg == null || arg.isBlank()) {
                continue;
            }
            bounded.add(truncate(arg, 512));
            if (bounded.size() >= 64) {
                break;
            }
        }
        try {
            return mapper.writeValueAsString(bounded);
        } catch (JsonProcessingException e) {
            return "[]";
        }
    }

    private String fieldSourcesJson(Map<String, String> fieldSources) {
        try {
            return mapper.writeValueAsString(fieldSources == null ? Map.of() : fieldSources);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize host field sources", e);
        }
    }

    private Map<String, String> parseFieldSources(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, String> parsed = mapper.readValue(json, new TypeReference<Map<String, String>>() { });
            return parsed == null ? Map.of() : parsed;
        } catch (JsonProcessingException e) {
            return Map.of();
        }
    }

    private static String sourceArray(List<HostSource> sources) {
        if (sources == null || sources.isEmpty()) {
            return "{}";
        }
        StringBuilder builder = new StringBuilder("{");
        for (int i = 0; i < sources.size(); i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(sources.get(i).code());
        }
        return builder.append('}').toString();
    }

    /** 公网地址已经规范化为 IP 字面量，可安全拼入数组字面量。 */
    private static String publicIpsArray(List<String> publicIps) {
        if (publicIps == null || publicIps.isEmpty()) {
            return "{}";
        }
        return "{" + String.join(",", publicIps) + "}";
    }

    private List<String> tombstoneIdentifiers(UUID tenantId, UUID projectId, UUID hostId) {
        org.springframework.jdbc.core.ResultSetExtractor<List<String>> extractor = rs -> {
            if (!rs.next()) {
                return List.of();
            }
            LinkedHashSet<String> keys = new LinkedHashSet<>();
            addIdentityKeys(keys, rs.getString("ip"), rs.getString("hostname"), null);
            String publicIps = rs.getString("public_ips");
            if (publicIps != null && !publicIps.isBlank()) {
                for (String value : publicIps.split(",")) {
                    addIdentityKeys(keys, value, null, null);
                }
            }
            addIdentityKeys(keys, rs.getString("agent_host_ip"), null, null);
            return new ArrayList<>(keys);
        };
        return jdbc.query(
                "select host(ip) as ip, hostname, agent_host_ip,"
                        + " (select string_agg(host(pub), ',') from unnest(public_ips) pub) as public_ips"
                        + " from host where tenant_id = ? and project_id = ? and id = ?",
                extractor, tenantId, projectId, hostId);
    }

    private void clearDeletionTombstones(UUID tenantId, UUID projectId, List<String> identifiers) {
        if (identifiers.isEmpty()) {
            return;
        }
        StringBuilder sql = new StringBuilder("delete from host_deletion_tombstone")
                .append(" where tenant_id = ? and project_id = ? and identifier in (");
        appendPlaceholders(sql, identifiers.size());
        sql.append(')');
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(projectId);
        args.addAll(identifiers);
        jdbc.update(sql.toString(), args.toArray());
    }

    private static List<String> identityKeys(String ip, String hostname, List<String> publicIps) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        addIdentityKeys(keys, ip, hostname, publicIps);
        return new ArrayList<>(keys);
    }

    private static void addIdentityKeys(Set<String> keys, String ip, String hostname, List<String> publicIps) {
        addIpOrHostKey(keys, ip);
        if (publicIps != null) {
            for (String value : publicIps) {
                addIpOrHostKey(keys, value);
            }
        }
        addHostKey(keys, hostname);
    }

    private static void addIpOrHostKey(Set<String> keys, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        String normalizedIp = normalizeIp(value);
        if (normalizedIp != null) {
            keys.add("ip:" + normalizedIp);
        } else {
            addHostKey(keys, value);
        }
    }

    private static void addHostKey(Set<String> keys, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (!normalized.isEmpty()) {
            keys.add("host:" + normalized);
        }
    }

    private static void appendPlaceholders(StringBuilder sql, int count) {
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sql.append(',');
            }
            sql.append('?');
        }
    }

    private static String normalizeIp(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return IpAddresses.isIpLiteral(trimmed) ? IpAddresses.normalizeIp(trimmed) : null;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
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
