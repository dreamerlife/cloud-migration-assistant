package com.cma.discovery.infra;

import com.cma.discovery.domain.HostRole;
import com.cma.discovery.domain.MiddlewareDetection;
import com.cma.discovery.domain.MiddlewareEvidence;
import com.cma.discovery.domain.MiddlewareType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T2-09 识别结果落库：来源优先级查询、替换中间件记录与证据 JSON、更新 host.roles */
@ExtendWith(MockitoExtension.class)
class JdbcHostDetectionRepositoryTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;

    private JdbcHostDetectionRepository repository;

    @BeforeEach
    void setUp() {
        repository = new JdbcHostDetectionRepository(jdbc, new ObjectMapper());
    }

    @Test
    void checksHostOwnershipWithinProject() {
        when(jdbc.queryForObject(contains("from host where tenant_id = ? and project_id = ? and id = ?"),
                eq(Integer.class), eq(TENANT), eq(PROJECT), eq(HOST))).thenReturn(1, 0);

        assertTrue(repository.hostExists(TENANT, PROJECT, HOST));
        assertFalse(repository.hostExists(TENANT, PROJECT, HOST));
    }

    @Test
    void findsSnapshotPayloadsOrderedBySourcePriority() {
        when(jdbc.query(contains("order by case s.source"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of("{}"));

        List<String> payloads = repository.findPayloadsByPriority(TENANT, PROJECT, HOST);

        assertTrue(payloads.size() == 1);
        verify(jdbc).query(contains("when 'agent' then 1 when 'ssh' then 2 when 'winrm' then 2"),
                any(RowMapper.class), eq(TENANT), eq(PROJECT), eq(HOST));
    }

    @Test
    void replacesMiddlewareAndUpdatesHostRoles() {
        MiddlewareDetection mysql = new MiddlewareDetection(MiddlewareType.MYSQL, "8.0.36",
                "pid:300", new MiddlewareEvidence("mysqld", 300, "/usr/sbin/mysqld", List.of(3306),
                "package", "mysql-server", null));
        MiddlewareDetection nginx = new MiddlewareDetection(MiddlewareType.NGINX, null,
                "pid:101", new MiddlewareEvidence("nginx", 101, "nginx: master", List.of(80),
                "missing", null, null));

        repository.replace(TENANT, PROJECT, HOST, List.of(HostRole.DATABASE, HostRole.WEB),
                List.of(mysql, nginx), NOW);

        verify(jdbc).update("delete from host_middleware where tenant_id = ? and project_id = ? and host_id = ?",
                TENANT, PROJECT, HOST);
        verify(jdbc).update(contains("insert into host_middleware"), any(UUID.class), eq(TENANT), eq(PROJECT),
                eq(HOST), eq("mysql"), eq("8.0.36"), eq("pid:300"),
                eq("{\"processName\":\"mysqld\",\"pid\":300,\"args\":\"/usr/sbin/mysqld\",\"ports\":[3306],"
                        + "\"versionSource\":\"package\",\"versionPackage\":\"mysql-server\",\"path\":null}"),
                eq(java.sql.Timestamp.from(NOW)));
        verify(jdbc).update(contains("insert into host_middleware"), any(UUID.class), eq(TENANT), eq(PROJECT),
                eq(HOST), eq("nginx"), eq((String) null), eq("pid:101"),
                eq("{\"processName\":\"nginx\",\"pid\":101,\"args\":\"nginx: master\",\"ports\":[80],"
                        + "\"versionSource\":\"missing\",\"versionPackage\":null,\"path\":null}"),
                eq(java.sql.Timestamp.from(NOW)));
        verify(jdbc).update(contains("update host set roles = ?::varchar(16)[]"), eq("{database,web}"),
                eq(TENANT), eq(PROJECT), eq(HOST));
    }

    @Test
    void writesEmptyRolesArrayWhenNoRoleInferred() {
        repository.replace(TENANT, PROJECT, HOST, List.of(), List.of(), NOW);

        verify(jdbc).update(contains("update host set roles = ?::varchar(16)[]"), eq("{}"),
                eq(TENANT), eq(PROJECT), eq(HOST));
    }
}
