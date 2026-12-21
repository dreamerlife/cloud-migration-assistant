package com.cma.perf.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.perf.domain.MetricHostLookup;
import com.cma.perf.domain.MetricIngestResult;
import com.cma.perf.domain.MetricNames;
import com.cma.perf.domain.MetricProjectAccess;
import com.cma.perf.domain.MetricRepository;
import com.cma.perf.domain.MetricRow;
import com.cma.perf.domain.MetricSample;
import com.cma.perf.infra.MetricPartitionMaintainer;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class MetricIngestServiceTest {

    @Test
    void filtersInvalidUnknownHostsAndEnsuresPartitions() {
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID nodeId = UUID.randomUUID();
        UUID hostId = UUID.randomUUID();

        MetricProjectAccess access = (t, p) -> {};
        MetricHostLookup lookup = (t, p, ips) -> Map.of("10.0.0.1", hostId);
        List<MetricRow> writtenRows = new ArrayList<>();
        MetricRepository repo = rows -> {
            writtenRows.addAll(rows);
            return rows.size();
        };
        MetricPartitionMaintainer maintainer = mock(MetricPartitionMaintainer.class);

        MetricIngestService service = new MetricIngestService(access, lookup, repo, maintainer);
        Instant ts = Instant.parse("2026-12-20T10:00:00Z");
        MetricIngestResult res = service.ingest(tenantId, projectId, nodeId, List.of(
                new MetricSample("10.0.0.1", MetricNames.CPU, ts, 10.0, 20.0),
                new MetricSample("10.0.0.2", MetricNames.CPU, ts, 10.0, 20.0), // unknown host
                new MetricSample("10.0.0.1", "bad_metric", ts, 10.0, 20.0),    // invalid metric
                new MetricSample("10.0.0.1", MetricNames.MEM, ts, Double.NaN, 1.0)
        ));

        assertEquals(4, res.received());
        assertEquals(1, res.written());
        assertEquals(1, res.skippedUnknownHost());
        assertEquals(2, res.skippedInvalid());
        assertEquals(1, writtenRows.size());
        verify(maintainer).ensurePartition(LocalDate.of(2026, 12, 20));
    }

    @Test
    void archivedProjectThrowsAndSkipsWrite() {
        UUID tenantId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID nodeId = UUID.randomUUID();
        AtomicInteger writes = new AtomicInteger();

        MetricProjectAccess access = (t, p) -> {
            throw new BizException(ErrorCode.PROJECT_ARCHIVED, "archived");
        };
        MetricRepository repo = rows -> {
            writes.incrementAndGet();
            return 0;
        };
        MetricPartitionMaintainer maintainer = mock(MetricPartitionMaintainer.class);
        MetricIngestService service = new MetricIngestService(access, (t, p, ips) -> Map.of(), repo, maintainer);

        BizException ex = assertThrows(BizException.class, () -> service.ingest(tenantId, projectId, nodeId,
                List.of(new MetricSample("10.0.0.1", MetricNames.CPU, Instant.now(), 1, 2))));
        assertEquals(ErrorCode.PROJECT_ARCHIVED, ex.errorCode());
        assertEquals(0, writes.get());
    }
}
