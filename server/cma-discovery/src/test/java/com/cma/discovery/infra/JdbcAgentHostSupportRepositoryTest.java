package com.cma.discovery.infra;

import com.cma.discovery.domain.AgentHostSupportRepository.KnownHost;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Agent 安装主机定位：IP/主机名优先，公网 IP 目标回退按云侧公网地址匹配；回退统计识别公网目标 */
@ExtendWith(MockitoExtension.class)
class JdbcAgentHostSupportRepositoryTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();

    @Mock
    private JdbcTemplate jdbc;

    private JdbcAgentHostSupportRepository repository;

    @BeforeEach
    void setUp() {
        repository = new JdbcAgentHostSupportRepository(jdbc);
    }

    @Test
    void resolvesPublicIpTargetViaCloudPublicIps() {
        when(jdbc.query(contains("host(ip) = ?"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());
        when(jdbc.query(contains("public_ips @> array[?::inet]"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(HOST));

        Optional<UUID> resolved = repository.findHostIdByTarget(TENANT, PROJECT, "47.1.2.3");

        assertTrue(resolved.isPresent());
        assertEquals(HOST, resolved.get());
    }

    @Test
    void hostnameTargetDoesNotQueryPublicIps() {
        when(jdbc.query(contains("host(ip) = ?"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of());

        assertTrue(repository.findHostIdByTarget(TENANT, PROJECT, "web-01.example.com").isEmpty());

        verify(jdbc, never()).query(contains("public_ips @>"), any(RowMapper.class), any(Object[].class));
    }

    @Test
    void countsFallbackHostsByPublicIpTarget() {
        KnownHost host = new KnownHost(HOST, "10.0.0.5", "ecs", "CentOS", "7.9", true, List.of("47.1.2.3"));
        when(jdbc.query(contains("from host where tenant_id"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(host));

        assertEquals(1, repository.countFallbackHosts(TENANT, PROJECT, List.of("47.1.2.3")));
        assertEquals(0, repository.countFallbackHosts(TENANT, PROJECT, List.of("47.9.9.9")));
    }

    @Test
    void blankTargetResolvesEmptyWithoutQuery() {
        assertTrue(repository.findHostIdByTarget(TENANT, PROJECT, " ").isEmpty());
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(Object[].class));
    }
}