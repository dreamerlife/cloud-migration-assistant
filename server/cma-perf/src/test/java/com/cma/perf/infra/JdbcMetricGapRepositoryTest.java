package com.cma.perf.infra;

import com.cma.perf.domain.MetricGap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JdbcMetricGapRepositoryTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final Instant FROM = Instant.parse("2026-12-20T10:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-20T12:00:00Z");

    @Mock
    private JdbcTemplate jdbc;

    @Test
    void readsDistinctTimestampsWithinTenant() throws Exception {
        Timestamp ts = Timestamp.from(FROM.plusSeconds(30));
        when(jdbc.query(contains("select distinct ts"), any(RowMapper.class),
                eq(TENANT), eq(HOST), eq(Timestamp.from(FROM)), eq(Timestamp.from(TO))))
                .thenAnswer(invocation -> {
                    RowMapper<Instant> mapper = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getTimestamp(1)).thenReturn(ts);
                    return List.of(mapper.mapRow(rs, 0));
                });

        JdbcMetricGapRepository repository = new JdbcMetricGapRepository(jdbc);
        assertEquals(List.of(ts.toInstant()),
                repository.findDistinctTimestamps(TENANT, HOST, FROM, TO));
    }

    @Test
    void replacesOverlappingGapsAndQueriesByHost() throws Exception {
        UUID gapId = UUID.randomUUID();
        MetricGap gap = new MetricGap(gapId, TENANT, PROJECT, HOST, FROM.plusSeconds(60), TO.minusSeconds(60));
        JdbcMetricGapRepository repository = new JdbcMetricGapRepository(jdbc);

        repository.replaceGaps(TENANT, PROJECT, HOST, FROM, TO, List.of(gap));
        verify(jdbc).update(contains("delete from metric_gap"),
                eq(TENANT), eq(PROJECT), eq(HOST), eq(Timestamp.from(FROM)), eq(Timestamp.from(TO)));
        verify(jdbc).update(contains("insert into metric_gap"),
                eq(gapId), eq(TENANT), eq(PROJECT), eq(HOST),
                eq(Timestamp.from(gap.startTs())), eq(Timestamp.from(gap.endTs())));

        when(jdbc.query(contains("from metric_gap"), any(RowMapper.class),
                eq(TENANT), eq(PROJECT), eq(HOST), eq(Timestamp.from(FROM)), eq(Timestamp.from(TO))))
                .thenAnswer(invocation -> {
                    RowMapper<MetricGap> mapper = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getObject(1, UUID.class)).thenReturn(gapId);
                    when(rs.getObject(2, UUID.class)).thenReturn(TENANT);
                    when(rs.getObject(3, UUID.class)).thenReturn(PROJECT);
                    when(rs.getObject(4, UUID.class)).thenReturn(HOST);
                    when(rs.getTimestamp(5)).thenReturn(Timestamp.from(gap.startTs()));
                    when(rs.getTimestamp(6)).thenReturn(Timestamp.from(gap.endTs()));
                    return List.of(mapper.mapRow(rs, 0));
                });
        assertEquals(List.of(gap), repository.findByHost(TENANT, PROJECT, HOST, FROM, TO));
    }
}
