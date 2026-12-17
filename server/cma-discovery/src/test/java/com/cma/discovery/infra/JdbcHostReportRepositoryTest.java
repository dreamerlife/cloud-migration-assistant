package com.cma.discovery.infra;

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
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T2-07 主机/连接基础落库：IP 与主机名路径、快照追加、连接去重合并与非法输入跳过 */
@ExtendWith(MockitoExtension.class)
class JdbcHostReportRepositoryTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;

    private JdbcHostReportRepository repository;

    @BeforeEach
    void setUp() {
        repository = new JdbcHostReportRepository(jdbc, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void savesHostByIpUpsertAndAppendsSnapshot() {
        when(jdbc.query(contains("on conflict (project_id, ip)"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(HOST));

        repository.saveHost(TENANT, PROJECT, "10.0.0.5", "db-01", "ssh", "{\"schema_version\":1}", NOW);

        verify(jdbc).update(contains("insert into host_snapshot"), any(UUID.class), eq(TENANT), eq(HOST), eq("ssh"),
                eq(java.sql.Timestamp.from(NOW)), eq("{\"schema_version\":1}"));
    }

    @Test
    void savesHostByHostnameCreatesHostWhenMissing() {
        when(jdbc.query(contains("hostname = ?"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());

        repository.saveHost(TENANT, PROJECT, "web-01.example.com", "web-01", "ssh", " ", NOW);

        verify(jdbc).update(contains("insert into host (id, tenant_id, project_id, hostname"),
                any(UUID.class), eq(TENANT), eq(PROJECT), eq("web-01"), eq("ssh"));
        verify(jdbc).update(contains("insert into host_snapshot"), any(UUID.class), eq(TENANT), any(UUID.class),
                eq("ssh"), eq(java.sql.Timestamp.from(NOW)), eq("{}"));
    }

    @Test
    void updatesExistingHostByHostnameAndAppendsSnapshot() {
        when(jdbc.query(contains("hostname = ?"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(HOST));

        repository.saveHost(TENANT, PROJECT, null, "web-01", "winrm", "{}", null);

        verify(jdbc).update(contains("update host set sources"), eq("winrm"), eq(HOST), eq(TENANT));
        verify(jdbc).update(contains("insert into host_snapshot"), any(UUID.class), eq(TENANT), eq(HOST),
                eq("winrm"), eq(java.sql.Timestamp.from(NOW)), eq("{}"));
    }

    @Test
    void skipsHostWithoutIpAndHostname() {
        repository.saveHost(TENANT, PROJECT, " ", null, "ssh", "{}", NOW);
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(Object[].class));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void savesConnectionResolvingSourceHostAndMergingDuplicates() {
        when(jdbc.query(contains("and ip = ?::inet"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(HOST));

        repository.saveConnection(TENANT, PROJECT, "10.0.0.5", "10.0.0.9", 3306, "java",
                NOW.minusSeconds(30), NOW, 3);

        verify(jdbc).update(contains("on conflict (project_id, src_host, dst_ip, dst_port) do update"),
                any(UUID.class), eq(TENANT), eq(PROJECT), eq(HOST), eq("10.0.0.9"), eq(3306), eq("java"),
                eq(java.sql.Timestamp.from(NOW.minusSeconds(30))), eq(java.sql.Timestamp.from(NOW)), eq(3L));
    }

    @Test
    void skipsConnectionWithInvalidInputOrUnknownSourceHost() {
        repository.saveConnection(TENANT, PROJECT, "not-ip", "10.0.0.9", 3306, "java", NOW, NOW, 1);
        repository.saveConnection(TENANT, PROJECT, "10.0.0.5", "not-ip", 3306, "java", NOW, NOW, 1);
        repository.saveConnection(TENANT, PROJECT, "10.0.0.5", "10.0.0.9", 0, "java", NOW, NOW, 1);
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(Object[].class));

        when(jdbc.query(contains("and ip = ?::inet"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        repository.saveConnection(TENANT, PROJECT, "10.0.0.5", "10.0.0.9", 3306, "java", NOW, NOW, 1);
        verify(jdbc, never()).update(contains("insert into connection"), any(Object[].class));
    }
}
