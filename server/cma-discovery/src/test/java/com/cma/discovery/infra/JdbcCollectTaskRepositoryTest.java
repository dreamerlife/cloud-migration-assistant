package com.cma.discovery.infra;

import com.cma.common.BizException;
import com.cma.common.CollectTaskStatus;
import com.cma.common.ErrorCode;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskFailure;
import com.cma.discovery.domain.CollectTaskJumpHost;
import com.cma.discovery.domain.CollectTaskOptions;
import com.cma.discovery.domain.CredentialRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JdbcCollectTaskRepositoryTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID NODE = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID RETRY_OF = UUID.randomUUID();
    private static final Instant AT = Instant.parse("2026-12-17T00:00:00Z");

    @Mock
    private JdbcTemplate jdbc;
    @Mock
    private ResultSet rs;

    @Mock
    private CredentialRepository credentials;

    private JdbcCollectTaskRepository repository;

    @BeforeEach
    void setUp() {
        repository = new JdbcCollectTaskRepository(jdbc, new ObjectMapper(), credentials);
    }

    private CollectTask task() {
        return new CollectTask(TASK, TENANT, PROJECT, NODE, "采集任务", "ssh", List.of("10.0.0.1", "web-01"),
                new CollectTaskOptions("prod-ssh", List.of(new CollectTaskJumpHost("jump:22", "jump-ssh")),
                        List.of("system"), 14, 100),
                CollectTaskStatus.COMPLETED, 100,
                List.of(new CollectTaskFailure("10.0.0.2", "connect_timeout", "timeout")), USER, RETRY_OF, AT,
                AT.plusSeconds(5), AT.plusSeconds(1), AT.plusSeconds(5));
    }

    @Test
    void mapsRowsWithJsonColumns() throws Exception {
        when(rs.getObject("id", UUID.class)).thenReturn(TASK);
        when(rs.getObject("tenant_id", UUID.class)).thenReturn(TENANT);
        when(rs.getObject("project_id", UUID.class)).thenReturn(PROJECT);
        when(rs.getObject("node_id", UUID.class)).thenReturn(NODE);
        when(rs.getString("name")).thenReturn("采集任务");
        when(rs.getString("method")).thenReturn("ssh");
        when(rs.getString("targets")).thenReturn("[\"10.0.0.1\",\"web-01\"]");
        when(rs.getString("options")).thenReturn("{\"credentialAlias\":\"prod-ssh\",\"jumpHosts\":"
                + "[{\"address\":\"jump:22\",\"credentialAlias\":\"jump-ssh\"}],\"items\":[\"system\"],"
                + "\"perfDays\":14,\"concurrency\":100}");
        when(rs.getString("status")).thenReturn("completed");
        when(rs.getInt("percent")).thenReturn(100);
        when(rs.getString("failures")).thenReturn("[{\"target\":\"10.0.0.2\",\"reason\":\"connect_timeout\","
                + "\"detail\":\"timeout\"}]");
        when(rs.getObject("created_by", UUID.class)).thenReturn(USER);
        when(rs.getObject("retry_of", UUID.class)).thenReturn(RETRY_OF);
        when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(AT));
        when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.from(AT.plusSeconds(5)));
        when(rs.getTimestamp("started_at")).thenReturn(Timestamp.from(AT.plusSeconds(1)));
        when(rs.getTimestamp("finished_at")).thenReturn(Timestamp.from(AT.plusSeconds(5)));
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            return List.of(mapper.mapRow(rs, 0));
        });

        Optional<CollectTask> found = repository.find(TENANT, PROJECT, TASK);

        assertTrue(found.isPresent());
        CollectTask mapped = found.get();
        assertEquals(TASK, mapped.id());
        assertEquals(CollectTaskStatus.COMPLETED, mapped.status());
        assertEquals(List.of("10.0.0.1", "web-01"), mapped.targets());
        assertEquals("prod-ssh", mapped.options().credentialAlias());
        assertEquals("jump:22", mapped.options().jumpHosts().get(0).address());
        assertEquals(14, mapped.options().perfDays());
        assertFalse(mapped.options().samplingEnabled());
        assertTrue(mapped.options().credentialVersions().isEmpty());
        assertEquals(100, mapped.options().concurrency());
        assertEquals("connect_timeout", mapped.failures().get(0).reason());
        assertEquals(RETRY_OF, mapped.retryOf());
        assertEquals(AT, mapped.createdAt());
        assertEquals(AT.plusSeconds(1), mapped.startedAt());
        assertEquals(AT.plusSeconds(5), mapped.finishedAt());
    }

    @Test
    void insertsSerializesJsonColumnsAndUpdatesRuntime() {
        CollectTask task = task();
        repository.insert(task);

        ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(jdbc).update(anyString(), args.capture(), args.capture(), args.capture(), args.capture(),
                args.capture(), args.capture(), args.capture(), args.capture(), args.capture(), args.capture(),
                args.capture(), args.capture(), args.capture(), args.capture(), args.capture(), args.capture(),
                args.capture());
        List<Object> values = args.getAllValues();
        assertEquals(TASK, values.get(0));
        assertEquals("[\"10.0.0.1\",\"web-01\"]", values.get(6));
        assertTrue(String.valueOf(values.get(7)).contains("\"credentialAlias\":\"prod-ssh\""));
        assertEquals("completed", values.get(8));
        assertTrue(String.valueOf(values.get(10)).contains("connect_timeout"));

        repository.updateRuntime(task);
        verify(jdbc).update(org.mockito.ArgumentMatchers.contains("update collect_task set status"),
                eq("completed"), eq(100), org.mockito.ArgumentMatchers.contains("connect_timeout"),
                eq(Timestamp.from(AT.plusSeconds(5))), eq(Timestamp.from(AT.plusSeconds(1))),
                eq(Timestamp.from(AT.plusSeconds(5))), eq(TENANT), eq(PROJECT), eq(TASK));
    }

    @Test
    void deleteRejectsActiveSamplingAndCleansDependents() {
        when(jdbc.queryForObject(contains("from perf_sampling"), eq(Long.class), eq(TENANT), eq(PROJECT), eq(TASK)))
                .thenReturn(1L, 0L);

        BizException active = assertThrows(BizException.class, () -> repository.delete(TENANT, PROJECT, TASK));
        assertEquals(ErrorCode.CONFLICT, active.errorCode());
        verify(jdbc, never()).update(anyString(), eq(TENANT), eq(PROJECT), eq(TASK));

        when(jdbc.update(anyString(), eq(TENANT), eq(PROJECT), eq(TASK))).thenReturn(1);
        assertTrue(repository.delete(TENANT, PROJECT, TASK));
        verify(jdbc).update(contains("delete from perf_sampling"), eq(TENANT), eq(PROJECT), eq(TASK));
        verify(jdbc).update(contains("update collect_task set retry_of = null"), eq(TENANT), eq(PROJECT), eq(TASK));
        verify(jdbc).update(contains("delete from collect_task"), eq(TENANT), eq(PROJECT), eq(TASK));
    }

    @Test
    void deletesCountsAndPages() {
        when(jdbc.update(anyString(), eq(TENANT), eq(PROJECT), eq(TASK))).thenReturn(1);
        assertTrue(repository.delete(TENANT, PROJECT, TASK));
        when(jdbc.update(anyString(), eq(TENANT), eq(PROJECT), eq(RETRY_OF))).thenReturn(0);
        assertFalse(repository.delete(TENANT, PROJECT, RETRY_OF));

        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(TENANT), eq(PROJECT))).thenReturn(7L);
        assertEquals(7L, repository.count(TENANT, PROJECT));

        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
        assertTrue(repository.findPage(TENANT, PROJECT, 0, 20).isEmpty());
        assertTrue(repository.findRecent(TENANT, PROJECT, 200).isEmpty());
    }
}
