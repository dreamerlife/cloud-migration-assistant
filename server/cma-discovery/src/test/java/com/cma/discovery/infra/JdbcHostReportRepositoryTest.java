package com.cma.discovery.infra;

import com.cma.discovery.domain.Host;
import com.cma.discovery.domain.HostSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T2-08 主机合并落库：按 IP / 主机名查找、插入或更新、快照追加、并发冲突重试与连接去重合并 */
@ExtendWith(MockitoExtension.class)
class JdbcHostReportRepositoryTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
    private static final String FULL_PAYLOAD = "{\"system\":{\"hostname\":\"db-01\",\"os_name\":\"centos\","
            + "\"os_version\":\"7.9\"},\"resources\":{\"vcpu\":4,\"mem_bytes\":8589934592}}";

    @Mock
    private JdbcTemplate jdbc;

    private JdbcHostReportRepository repository;

    @BeforeEach
    void setUp() {
        repository = new JdbcHostReportRepository(jdbc, Clock.fixed(NOW, ZoneOffset.UTC), new ObjectMapper());
    }

    private static Host existing(String ip, String hostname, List<HostSource> sources,
                                 Map<String, String> fieldSources) {
        return new Host(HOST, TENANT, PROJECT, ip, hostname, "centos", "7.9", 4, 8, sources, fieldSources,
                List.of());
    }

    @Test
    void insertsNewHostByIpWithMergedFieldsAndSnapshot() {
        when(jdbc.query(contains("and ip = ?::inet"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        when(jdbc.update(contains("insert into host ("), any(Object[].class))).thenReturn(1);

        repository.saveHost(TENANT, PROJECT, "10.0.0.5", "DB-01.Example.com.", HostSource.SSH, FULL_PAYLOAD, NOW);

        verify(jdbc).update(contains("insert into host ("), any(UUID.class), eq(TENANT), eq(PROJECT),
                eq("10.0.0.5"), eq("db-01"), eq("centos"), eq("7.9"), eq(4), eq(8), eq("{ssh}"),
                eq("{\"hostname\":\"ssh\",\"ip\":\"ssh\",\"mem_gb\":\"ssh\",\"os_name\":\"ssh\","
                        + "\"os_version\":\"ssh\",\"vcpu\":\"ssh\"}"), eq("{}"));
        verify(jdbc).update(contains("insert into host_snapshot"), any(UUID.class), eq(TENANT), any(UUID.class),
                eq("ssh"), eq(java.sql.Timestamp.from(NOW)), eq(FULL_PAYLOAD));
        // 非云 API 来源不得清除删除墓碑
        verify(jdbc, never()).update(contains("delete from host_deletion_tombstone"), any(Object[].class));
    }

    @Test
    void updatesExistingHostByIpApplyingFieldPriority() {
        Host current = existing("10.0.0.5", "db-01", List.of(HostSource.SSH),
                Map.of("ip", "ssh", "hostname", "ssh", "os_name", "ssh", "os_version", "ssh", "vcpu", "ssh",
                        "mem_gb", "ssh"));
        when(jdbc.query(contains("and ip = ?::inet"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(current));
        String agentPayload = "{\"system\":{\"hostname\":\"db-01\"},\"resources\":{\"vcpu\":8,"
                + "\"mem_bytes\":17179869184}}";

        repository.saveHost(TENANT, PROJECT, "10.0.0.5", "db-01", HostSource.AGENT, agentPayload, NOW);

        verify(jdbc).update(contains("update host set"), eq("10.0.0.5"), eq("db-01"), eq("centos"), eq("7.9"),
                eq(8), eq(16), eq("{agent,ssh}"),
                eq("{\"hostname\":\"agent\",\"ip\":\"agent\",\"mem_gb\":\"agent\",\"os_name\":\"ssh\","
                        + "\"os_version\":\"ssh\",\"vcpu\":\"agent\"}"),
                eq("{}"), eq(HOST), eq(TENANT));
        verify(jdbc).update(contains("insert into host_snapshot"), any(UUID.class), eq(TENANT), eq(HOST),
                eq("agent"), eq(java.sql.Timestamp.from(NOW)), eq(agentPayload));
    }

    @Test
    void matchesExistingCloudHostByInstanceIdAndRefreshesIpHostnameAndSpec() {
        Host current = new Host(HOST, TENANT, PROJECT, "10.0.0.5", "ecs-old", "centos", "7.9", 4, 8,
                List.of(HostSource.CLOUD_API),
                Map.of("ip", "cloud_api", "hostname", "cloud_api", "os_name", "cloud_api",
                        "os_version", "cloud_api", "vcpu", "cloud_api", "mem_gb", "cloud_api"), List.of());
        when(jdbc.query(contains("hs.payload->'cloud'->>'instance_id'"), any(RowMapper.class),
                any(Object[].class))).thenReturn(List.of(current));
        String payload = "{\"system\":{\"hostname\":\"ecs-renamed\",\"os_name\":\"Ubuntu\",\"os_version\":\"22.04\"},"
                + "\"resources\":{\"vcpu\":8,\"mem_bytes\":17179869184},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-abc\"}}";

        UUID hostId = repository.saveHost(TENANT, PROJECT, "10.0.0.9", "ecs-renamed",
                HostSource.CLOUD_API, payload, NOW);

        assertEquals(HOST, hostId);
        verify(jdbc).update(contains("update host set"), eq("10.0.0.9"), eq("ecs-renamed"), eq("Ubuntu"),
                eq("22.04"), eq(8), eq(16), eq("{cloud_api}"),
                eq("{\"hostname\":\"cloud_api\",\"ip\":\"cloud_api\",\"mem_gb\":\"cloud_api\","
                        + "\"os_name\":\"cloud_api\",\"os_version\":\"cloud_api\",\"vcpu\":\"cloud_api\"}"),
                eq("{}"), eq(HOST), eq(TENANT));
        verify(jdbc).update(contains("insert into host_snapshot"), any(UUID.class), eq(TENANT), eq(HOST),
                eq("cloud_api"), eq(java.sql.Timestamp.from(NOW)), eq(payload));
    }

    @Test
    void fallsBackToIpMatchWhenCloudInstanceIdNotFound() {
        Host current = new Host(HOST, TENANT, PROJECT, "10.0.0.5", "ecs-old", "centos", "7.9", 4, 8,
                List.of(HostSource.CLOUD_API),
                Map.of("ip", "cloud_api", "hostname", "cloud_api", "os_name", "cloud_api",
                        "os_version", "cloud_api", "vcpu", "cloud_api", "mem_gb", "cloud_api"), List.of());
        when(jdbc.query(contains("hs.payload->'cloud'->>'instance_id'"), any(RowMapper.class),
                any(Object[].class))).thenReturn(List.of());
        when(jdbc.query(contains("and ip = ?::inet"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(current));
        String payload = "{\"system\":{\"hostname\":\"ecs-new\"},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-new\"}}";

        UUID hostId = repository.saveHost(TENANT, PROJECT, "10.0.0.5", "ecs-new",
                HostSource.CLOUD_API, payload, NOW);

        assertEquals(HOST, hostId);
        verify(jdbc).update(contains("update host set"), eq("10.0.0.5"), eq("ecs-new"), eq("centos"), eq("7.9"),
                eq(4), eq(8), eq("{cloud_api}"), anyString(), eq("{}"), eq(HOST), eq(TENANT));
    }

    @Test
    void mergesPublicIpCollectionIntoCloudHostKeepingPrivateIdentity() {
        Host current = new Host(HOST, TENANT, PROJECT, "10.0.0.5", "ecs-web", "centos", "7.9", 4, 8,
                List.of(HostSource.CLOUD_API),
                Map.of("ip", "cloud_api", "hostname", "cloud_api", "os_name", "cloud_api",
                        "os_version", "cloud_api", "vcpu", "cloud_api", "mem_gb", "cloud_api"),
                List.of("47.1.2.3"));
        when(jdbc.query(contains("and ip = ?::inet"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        when(jdbc.query(contains("public_ips @> array[?::inet]"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(current));

        UUID hostId = repository.saveHost(TENANT, PROJECT, "47.1.2.3", "ecs-web", HostSource.SSH, FULL_PAYLOAD, NOW);

        assertEquals(HOST, hostId);
        verify(jdbc).update(contains("update host set"), eq("10.0.0.5"), eq("db-01"), eq("centos"), eq("7.9"),
                eq(4), eq(8), eq("{ssh,cloud_api}"),
                eq("{\"hostname\":\"ssh\",\"ip\":\"cloud_api\",\"mem_gb\":\"ssh\",\"os_name\":\"ssh\","
                        + "\"os_version\":\"ssh\",\"vcpu\":\"ssh\"}"),
                eq("{47.1.2.3}"), eq(HOST), eq(TENANT));
    }

    @Test
    void exactIpMatchTakesPrecedenceOverPublicIpMatch() {
        Host byIp = existing("47.1.2.3", "edge", List.of(HostSource.SSH), Map.of("ip", "ssh"));
        when(jdbc.query(contains("and ip = ?::inet"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(byIp));

        repository.saveHost(TENANT, PROJECT, "47.1.2.3", "edge", HostSource.AGENT, FULL_PAYLOAD, NOW);

        verify(jdbc, never()).query(contains("public_ips @>"), any(RowMapper.class), any(Object[].class));
        verify(jdbc).update(contains("update host set"), eq("47.1.2.3"), any(), any(), any(), any(), any(),
                any(), any(), any(), eq(HOST), eq(TENANT));
    }

    @Test
    void cloudApiRefreshesPublicIpsWholesaleAndKeepsWhenKeyMissing() {
        Host current = new Host(HOST, TENANT, PROJECT, "10.0.0.5", "ecs-web", "centos", "7.9", 4, 8,
                List.of(HostSource.CLOUD_API), Map.of("ip", "cloud_api"), List.of("47.1.2.3"));
        when(jdbc.query(contains("hs.payload->'cloud'->>'instance_id'"), any(RowMapper.class),
                any(Object[].class))).thenReturn(List.of(current));
        String base = "{\"system\":{\"hostname\":\"ecs-web\"},\"cloud\":{\"provider\":\"aliyun\","
                + "\"region\":\"cn-hangzhou\",\"instance_id\":\"i-abc\"";

        // 换绑：整体替换
        repository.saveHost(TENANT, PROJECT, "10.0.0.5", "ecs-web", HostSource.CLOUD_API,
                base + ",\"public_ips\":[\"47.9.9.9\"]}}", NOW);
        verify(jdbc).update(contains("update host set"), eq("10.0.0.5"), any(), any(), any(), any(), any(),
                any(), any(), eq("{47.9.9.9}"), eq(HOST), eq(TENANT));

        // 解绑：空数组清空
        repository.saveHost(TENANT, PROJECT, "10.0.0.5", "ecs-web", HostSource.CLOUD_API,
                base + ",\"public_ips\":[]}}", NOW);
        verify(jdbc).update(contains("update host set"), eq("10.0.0.5"), any(), any(), any(), any(), any(),
                any(), any(), eq("{}"), eq(HOST), eq(TENANT));

        // 旧节点未上报键：保持原值
        repository.saveHost(TENANT, PROJECT, "10.0.0.5", "ecs-web", HostSource.CLOUD_API, base + "}}", NOW);
        verify(jdbc, times(1)).update(contains("update host set"), eq("10.0.0.5"), any(), any(), any(), any(),
                any(), any(), any(), eq("{47.1.2.3}"), eq(HOST), eq(TENANT));
    }

    @Test
    void deletesHostAndDependentRowsForCloudReconcile() {
        when(jdbc.query(contains("select host(ip) as ip, hostname, agent_host_ip"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(TENANT), eq(PROJECT), eq(HOST)))
                .thenReturn(List.of("ip:10.0.0.5", "host:ecs-web"));

        repository.deleteHost(TENANT, PROJECT, HOST);

        verify(jdbc).update(contains("delete from host_deletion_tombstone where tenant_id = ? and project_id = ? and expires_at <= ?"),
                eq(TENANT), eq(PROJECT), any(java.sql.Timestamp.class));
        verify(jdbc).update(contains("insert into host_deletion_tombstone"), any(UUID.class), eq(TENANT), eq(PROJECT),
                eq("ip:10.0.0.5"), any(java.sql.Timestamp.class), any(java.sql.Timestamp.class));
        verify(jdbc).update(contains("insert into host_deletion_tombstone"), any(UUID.class), eq(TENANT), eq(PROJECT),
                eq("host:ecs-web"), any(java.sql.Timestamp.class), any(java.sql.Timestamp.class));
        verify(jdbc).update(contains("delete from host_snapshot where"), eq(TENANT), eq(HOST));
        verify(jdbc).update(contains("delete from host_middleware where"), eq(TENANT), eq(PROJECT), eq(HOST));
        verify(jdbc).update(contains("delete from metric_gap where"), eq(TENANT), eq(PROJECT), eq(HOST));
        verify(jdbc).update(contains("delete from perf_sampling_binding where"), eq(TENANT), eq(PROJECT), eq(HOST));
        verify(jdbc).update(contains("delete from perf_sampling where"), eq(TENANT), eq(PROJECT), eq(HOST));
        verify(jdbc).update(contains("delete from assessment_auto where"), eq(TENANT), eq(HOST));
        verify(jdbc).update(contains("delete from assessment_override where"), eq(TENANT), eq(HOST));
        verify(jdbc).update(contains("delete from inventory_adjustment where"), eq(TENANT), eq(PROJECT), eq(HOST));
        verify(jdbc).update(contains("delete from risk where"), eq(TENANT), eq(PROJECT), eq(HOST));
        verify(jdbc).update(contains("delete from metric_1m where"), eq(TENANT), eq(HOST));
        verify(jdbc).update(contains("delete from host where"), eq(TENANT), eq(PROJECT), eq(HOST));
    }

    @Test
    void suppressesTombstonedAgentReportAndRenewsTombstone() {
        when(jdbc.queryForObject(contains("from host_deletion_tombstone"), eq(Boolean.class),
                any(Object[].class))).thenReturn(true);

        UUID hostId = repository.saveHost(TENANT, PROJECT, "10.0.0.5", "ECS-WEB.Example.com.",
                HostSource.AGENT, "{}", NOW);

        assertNull(hostId);
        verify(jdbc).update(contains("update host_deletion_tombstone set expires_at = ?"),
                any(java.sql.Timestamp.class), eq(TENANT), eq(PROJECT), any(java.sql.Timestamp.class),
                eq("ip:10.0.0.5"), eq("host:ecs-web.example.com"));
        verify(jdbc, never()).update(contains("insert into host ("), any(Object[].class));
        verify(jdbc, never()).update(contains("insert into host_snapshot"), any(Object[].class));
        verify(jdbc, never()).update(contains("delete from host_deletion_tombstone where tenant_id = ? and project_id = ? and identifier in"),
                any(Object[].class));
    }

    @Test
    void keepsExistingIpWhenTargetIpOwnedByAnotherHost() {
        Host current = new Host(HOST, TENANT, PROJECT, "10.0.0.5", "ecs-old", "centos", "7.9", 4, 8,
                List.of(HostSource.CLOUD_API),
                Map.of("ip", "cloud_api", "hostname", "cloud_api", "os_name", "cloud_api",
                        "os_version", "cloud_api", "vcpu", "cloud_api", "mem_gb", "cloud_api"), List.of());
        when(jdbc.query(contains("hs.payload->'cloud'->>'instance_id'"), any(RowMapper.class),
                any(Object[].class))).thenReturn(List.of(current));
        when(jdbc.queryForObject(contains("select count(*) from host"), eq(Integer.class), eq(TENANT),
                eq(PROJECT), eq("10.0.0.9"), eq(HOST))).thenReturn(1);
        String payload = "{\"system\":{\"hostname\":\"ecs-renamed\",\"os_name\":\"Ubuntu\",\"os_version\":\"22.04\"},"
                + "\"resources\":{\"vcpu\":8,\"mem_bytes\":17179869184},"
                + "\"cloud\":{\"provider\":\"aliyun\",\"region\":\"cn-hangzhou\",\"instance_id\":\"i-abc\"}}";

        UUID hostId = repository.saveHost(TENANT, PROJECT, "10.0.0.9", "ecs-renamed",
                HostSource.CLOUD_API, payload, NOW);

        assertEquals(HOST, hostId);
        verify(jdbc).update(contains("update host set"), eq("10.0.0.5"), eq("ecs-renamed"), eq("Ubuntu"),
                eq("22.04"), eq(8), eq(16), eq("{cloud_api}"),
                eq("{\"hostname\":\"cloud_api\",\"ip\":\"cloud_api\",\"mem_gb\":\"cloud_api\","
                        + "\"os_name\":\"cloud_api\",\"os_version\":\"cloud_api\",\"vcpu\":\"cloud_api\"}"),
                eq("{}"), eq(HOST), eq(TENANT));
    }

    @Test
    void insertsHostnameOnlyHostWhenNoIpMatch() {
        when(jdbc.query(contains("project_id = ? and lower(hostname)"), any(RowMapper.class),
                any(Object[].class))).thenReturn(List.of());
        when(jdbc.update(contains("insert into host ("), any(Object[].class))).thenReturn(1);

        repository.saveHost(TENANT, PROJECT, "WEB-01.Example.com.", "WEB-01.", HostSource.IMPORT, " ", NOW);

        verify(jdbc).update(contains("insert into host ("), any(UUID.class), eq(TENANT), eq(PROJECT), eq(""),
                eq("web-01"), isNull(), isNull(), isNull(), isNull(), eq("{import}"),
                eq("{\"hostname\":\"import\"}"), eq("{}"));
        verify(jdbc).update(contains("insert into host_snapshot"), any(UUID.class), eq(TENANT), any(UUID.class),
                eq("import"), eq(java.sql.Timestamp.from(NOW)), eq("{}"));
    }

    @Test
    void adoptsHostnameOnlyHostWhenIpArrivesLater() {
        Host nameOnly = new Host(HOST, TENANT, PROJECT, null, "web-01", null, null, null, null,
                List.of(HostSource.IMPORT), Map.of("hostname", "import"), List.of());
        when(jdbc.query(contains("and ip = ?::inet"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        when(jdbc.query(contains("public_ips @> array[?::inet]"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        when(jdbc.query(contains("ip is null and lower(hostname)"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(nameOnly));

        repository.saveHost(TENANT, PROJECT, "10.0.0.30", "web-01", HostSource.SSH,
                "{\"system\":{\"os_name\":\"ubuntu\"}}", NOW);

        verify(jdbc).update(contains("update host set"), eq("10.0.0.30"), eq("web-01"), eq("ubuntu"), isNull(),
                isNull(), isNull(), eq("{ssh,import}"),
                eq("{\"hostname\":\"ssh\",\"ip\":\"ssh\",\"os_name\":\"ssh\"}"), eq("{}"), eq(HOST), eq(TENANT));
        verify(jdbc, never()).update(contains("insert into host ("), any(Object[].class));
    }

    @Test
    void retriesMergeWhenConcurrentInsertConflicts() {
        Host current = existing("10.0.0.5", "db-01", List.of(HostSource.SSH),
                Map.of("ip", "ssh", "hostname", "ssh", "os_name", "ssh", "os_version", "ssh", "vcpu", "ssh",
                        "mem_gb", "ssh"));
        when(jdbc.query(contains("and ip = ?::inet"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(), List.of(current));
        when(jdbc.update(contains("insert into host ("), any(Object[].class))).thenReturn(0);

        repository.saveHost(TENANT, PROJECT, "10.0.0.5", "db-01", HostSource.AGENT, FULL_PAYLOAD, NOW);

        verify(jdbc).update(contains("update host set"), eq("10.0.0.5"), eq("db-01"), eq("centos"), eq("7.9"),
                eq(4), eq(8), eq("{agent,ssh}"), anyString(), eq("{}"), eq(HOST), eq(TENANT));
        verify(jdbc).update(contains("insert into host_snapshot"), any(UUID.class), eq(TENANT), eq(HOST),
                eq("agent"), eq(java.sql.Timestamp.from(NOW)), eq(FULL_PAYLOAD));
    }

    @Test
    void skipsHostWithoutIpAndHostnameOrWithoutSource() {
        repository.saveHost(TENANT, PROJECT, " ", null, HostSource.SSH, "{}", NOW);
        repository.saveHost(TENANT, PROJECT, "10.0.0.5", "db-01", null, "{}", NOW);
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(Object[].class));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void savesConnectionResolvingSourceHostAndMergingDuplicates() {
        when(jdbc.query(contains("(ip = ?::inet or public_ips @>"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(HOST));

        repository.saveConnection(TENANT, PROJECT, "10.0.0.5", "10.0.0.9", 3306, "java",
                NOW.minusSeconds(30), NOW, 3, "udp", List.of("-jar", "app.jar"));

        verify(jdbc).update(contains("on conflict (project_id, src_host, dst_ip, dst_port, protocol) do update"),
                any(UUID.class), eq(TENANT), eq(PROJECT), eq(HOST), eq("10.0.0.9"), eq(3306), eq("java"),
                eq("udp"), eq("[\"-jar\",\"app.jar\"]"),
                eq(java.sql.Timestamp.from(NOW.minusSeconds(30))), eq(java.sql.Timestamp.from(NOW)), eq(3L));
    }

    @Test
    void preservesUdpTransportForIpv6Connections() {
        when(jdbc.query(contains("(ip = ?::inet or public_ips @>"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(HOST));

        repository.saveConnection(TENANT, PROJECT, "2001:db8::1", "2001:db8::2", 53, "svc",
                NOW, NOW, 1, "udp6", List.of());

        verify(jdbc).update(contains("insert into connection"), any(UUID.class), eq(TENANT), eq(PROJECT),
                eq(HOST), eq("2001:db8:0:0:0:0:0:2"), eq(53), eq("svc"), eq("udp"), eq("[]"),
                eq(java.sql.Timestamp.from(NOW)), eq(java.sql.Timestamp.from(NOW)), eq(1L));
    }

    @Test
    void skipsConnectionWithInvalidInputOrUnknownSourceHost() {
        repository.saveConnection(TENANT, PROJECT, "not-ip", "10.0.0.9", 3306, "java", NOW, NOW, 1, "tcp", List.of());
        repository.saveConnection(TENANT, PROJECT, "10.0.0.5", "not-ip", 3306, "java", NOW, NOW, 1, "tcp", List.of());
        repository.saveConnection(TENANT, PROJECT, "10.0.0.5", "10.0.0.9", 0, "java", NOW, NOW, 1, "tcp", List.of());
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(Object[].class));

        when(jdbc.query(contains("(ip = ?::inet or public_ips @>"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        repository.saveConnection(TENANT, PROJECT, "10.0.0.5", "10.0.0.9", 3306, "java", NOW, NOW, 1, "tcp", List.of());
        verify(jdbc, never()).update(contains("insert into connection"), any(Object[].class));
    }
}
