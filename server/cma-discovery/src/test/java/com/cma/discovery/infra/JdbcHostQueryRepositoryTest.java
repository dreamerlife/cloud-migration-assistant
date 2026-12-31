package com.cma.discovery.infra;

import com.cma.discovery.domain.HostDetail;
import com.cma.discovery.domain.HostFilter;
import com.cma.discovery.domain.HostFilterOptions;
import com.cma.discovery.domain.HostPowerStatus;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.HostSummary;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T2-11 资源清单查询仓储：筛选 SQL 与参数、详情中间件、筛选项与转义 */
@ExtendWith(MockitoExtension.class)
class JdbcHostQueryRepositoryTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final UUID APP = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-18T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;

    private JdbcHostQueryRepository repository;

    @BeforeEach
    void setUp() {
        repository = new JdbcHostQueryRepository(jdbc, new ObjectMapper());
    }

    private HostSummary summary() {
        return new HostSummary(HOST, PROJECT, "10.0.0.5", "db-01", "centos", "7.9", 4, 8, APP, "核心系统",
                List.of("ssh"), List.of("闲置"), List.of("database"), Map.of("os_name", "ssh"), NOW);
    }

    @Test
    void findPageAppliesKeywordSourceAppTagAndPagination() {
        when(jdbc.query(contains("from host h left join application a"), any(RowMapper.class),
                any(Object[].class))).thenReturn(List.of(summary()));

        List<HostSummary> rows = repository.findPage(TENANT, PROJECT,
                new HostFilter("50%_x\\", HostSource.SSH, APP, "闲置", null, null), 20, 10);

        assertEquals(1, rows.size());
        verify(jdbc).query(contains("h.hostname ilike ? escape '\\'"), any(RowMapper.class), eq(TENANT), eq(PROJECT),
                eq("%50\\%\\_x\\\\%"), eq("%50\\%\\_x\\\\%"), eq("%50\\%\\_x\\\\%"), eq("ssh"), eq(APP), eq("闲置"),
                eq(10), eq(20L));
    }

    @Test
    void countUsesSameFiltersWithoutJoin() {
        when(jdbc.queryForObject(contains("select count(*) from host h"), eq(Long.class), any(Object[].class)))
                .thenReturn(42L);

        long total = repository.count(TENANT, PROJECT, new HostFilter("db", null, null, null, null, null));

        assertEquals(42L, total);
        verify(jdbc).queryForObject(contains("select count(*) from host h"), eq(Long.class), eq(TENANT), eq(PROJECT),
                eq("%db%"), eq("%db%"), eq("%db%"));
    }

    @Test
    void filtersLatestCloudAndAgentStateBeforePaginationAndCount() {
        HostFilter filter = new HostFilter(null, null, null, null, HostPowerStatus.STOPPED, "installed");
        repository.findPage(TENANT, PROJECT, filter, 20, 10);
        repository.count(TENANT, PROJECT, filter);
        String predicate = "cloud.raw_status in (?,?) and h.agent_status = ?";
        verify(jdbc).query(contains(predicate), any(RowMapper.class), eq(TENANT), eq(PROJECT),
                eq("stopped"), eq("shutoff"), eq("installed"), eq(10), eq(20L));
        verify(jdbc).queryForObject(contains(predicate), eq(Long.class), eq(TENANT), eq(PROJECT),
                eq("stopped"), eq("shutoff"), eq("installed"));
    }

    @Test
    void filtersMissingStatesSeparatelyFromUnknownStates() {
        repository.count(TENANT, PROJECT, new HostFilter(null, null, null, null, HostPowerStatus.NONE, "none"));
        verify(jdbc).queryForObject(contains("cloud.raw_status is null and h.agent_status is null"),
                eq(Long.class), eq(TENANT), eq(PROJECT));
        repository.count(TENANT, PROJECT, new HostFilter(null, null, null, null, HostPowerStatus.UNKNOWN, null));
        verify(jdbc).queryForObject(contains("cloud.raw_status not in ("), eq(Long.class), any(Object[].class));
    }

    @Test
    void findDetailLoadsMiddlewareEvidence() {
        when(jdbc.query(contains("from host h left join application a"), any(RowMapper.class),
                any(Object[].class))).thenReturn(List.of(summary()));
        java.util.Map<String, Object> evidence = new java.util.HashMap<>();
        evidence.put("processName", "mysqld");
        evidence.put("ports", List.of(3306));
        evidence.put("path", null);
        HostDetail.MiddlewareEntry mysql = new HostDetail.MiddlewareEntry("mysql", "8.0.36", "pid:300", evidence);
        when(jdbc.query(contains("from host_middleware"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(mysql));

        Optional<HostDetail> detail = repository.findDetail(TENANT, PROJECT, HOST);

        assertTrue(detail.isPresent());
        assertEquals("db-01", detail.get().host().hostname());
        assertEquals(1, detail.get().middleware().size());
        assertEquals("mysql", detail.get().middleware().get(0).type());
        verify(jdbc).query(contains("order by type, instance_key"), any(RowMapper.class), eq(TENANT), eq(PROJECT),
                eq(HOST));
    }

    @Test
    void findDetailReturnsEmptyWhenHostMissing() {
        when(jdbc.query(contains("from host h left join application a"), any(RowMapper.class),
                any(Object[].class))).thenReturn(List.of());
        assertTrue(repository.findDetail(TENANT, PROJECT, HOST).isEmpty());
    }

    @Test
    void findFilterOptionsReturnsApplicationsSourcesAndTags() {
        when(jdbc.query(contains("from application"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(new HostFilterOptions.Application(APP, "核心系统")));
        when(jdbc.query(contains("unnest(h.sources)"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of("agent", "ssh"));
        when(jdbc.query(contains("unnest(h.flags)"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of("闲置"));

        HostFilterOptions options = repository.findFilterOptions(TENANT, PROJECT);

        assertEquals(1, options.applications().size());
        assertEquals("核心系统", options.applications().get(0).name());
        assertEquals(List.of("agent", "ssh"), options.sources());
        assertEquals(List.of("闲置"), options.tags());
    }
}
