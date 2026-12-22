package com.cma.perf.infra;

import com.cma.perf.domain.MetricRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.postgresql.PGConnection;
import org.postgresql.copy.CopyManager;

import javax.sql.DataSource;
import java.io.Reader;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JdbcMetricRepositoryTest {

    @Mock
    private DataSource dataSource;

    @Test
    void returnsZeroForEmptyRowsWithoutConnection() {
        JdbcMetricRepository repository = new JdbcMetricRepository(dataSource);
        assertEquals(0, repository.copyUpsert(null));
        assertEquals(0, repository.copyUpsert(List.of()));
        verifyNoInteractions(dataSource);
    }

    @Test
    void copiesDeduplicatedRowsToStageAndUpserts() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        PGConnection pgConnection = mock(PGConnection.class);
        CopyManager copyManager = mock(CopyManager.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(connection.unwrap(PGConnection.class)).thenReturn(pgConnection);
        when(pgConnection.getCopyAPI()).thenReturn(copyManager);
        when(statement.executeUpdate(contains("insert into metric_1m"))).thenReturn(2);

        UUID tenant = UUID.randomUUID();
        UUID host = UUID.randomUUID();
        Instant ts = Instant.parse("2026-12-20T10:00:00Z");
        List<MetricRow> rows = List.of(
                new MetricRow(tenant, host, "cpu", ts, 10.0, 20.0),
                new MetricRow(tenant, host, "cpu", ts, 30.0, 40.0));

        JdbcMetricRepository repository = new JdbcMetricRepository(dataSource);
        assertEquals(2, repository.copyUpsert(rows));

        verify(statement).execute(contains("create temp table if not exists _metric_1m_stage"));
        verify(statement).execute("truncate table _metric_1m_stage");
        ArgumentCaptor<Reader> reader = ArgumentCaptor.forClass(Reader.class);
        verify(copyManager).copyIn(eq(
                "copy _metric_1m_stage (tenant_id, host_id, metric, ts, avg, max, source) from stdin with (format csv)"),
                reader.capture());
        String csv = readAll(reader.getValue());
        List<String> lines = csv.lines().toList();
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains(tenant + "," + host + ",cpu," + ts + ",30.0,40.0,"));
    }

    @Test
    void sameBatchConflictKeepsHigherPrioritySource() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        PGConnection pgConnection = mock(PGConnection.class);
        CopyManager copyManager = mock(CopyManager.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(connection.unwrap(PGConnection.class)).thenReturn(pgConnection);
        when(pgConnection.getCopyAPI()).thenReturn(copyManager);
        when(statement.executeUpdate(contains("insert into metric_1m"))).thenReturn(1);

        UUID tenant = UUID.randomUUID();
        UUID host = UUID.randomUUID();
        Instant ts = Instant.parse("2026-12-20T10:00:00Z");
        List<MetricRow> rows = List.of(
                new MetricRow(tenant, host, "cpu", ts, 10.0, 20.0, "agent"),
                new MetricRow(tenant, host, "cpu", ts, 30.0, 40.0, "ssh"),
                new MetricRow(tenant, host, "cpu", ts, 50.0, 60.0, "cloud_api"));

        JdbcMetricRepository repository = new JdbcMetricRepository(dataSource);
        assertEquals(1, repository.copyUpsert(rows));

        ArgumentCaptor<Reader> reader = ArgumentCaptor.forClass(Reader.class);
        verify(copyManager).copyIn(anyString(), reader.capture());
        String csv = readAll(reader.getValue());
        List<String> lines = csv.lines().toList();
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains(",10.0,20.0,\"agent\""), lines.get(0));
    }

    @Test
    void wrapsCopyFailureAsIllegalStateException() throws Exception {
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        PGConnection pgConnection = mock(PGConnection.class);
        CopyManager copyManager = mock(CopyManager.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(connection.unwrap(PGConnection.class)).thenReturn(pgConnection);
        when(pgConnection.getCopyAPI()).thenReturn(copyManager);
        when(copyManager.copyIn(anyString(), org.mockito.ArgumentMatchers.any(Reader.class)))
                .thenThrow(new SQLException("copy failed"));

        JdbcMetricRepository repository = new JdbcMetricRepository(dataSource);
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> repository.copyUpsert(
                List.of(new MetricRow(UUID.randomUUID(), UUID.randomUUID(), "cpu", Instant.now(), 1.0, 2.0))));
        assertEquals("metric_1m COPY batch insert failed", error.getMessage());
        verify(statement, never()).executeUpdate(contains("insert into metric_1m"));
    }

    private static String readAll(Reader reader) throws Exception {
        StringBuilder out = new StringBuilder();
        char[] buffer = new char[256];
        int read;
        while ((read = reader.read(buffer)) >= 0) {
            out.append(buffer, 0, read);
        }
        return out.toString();
    }
}
