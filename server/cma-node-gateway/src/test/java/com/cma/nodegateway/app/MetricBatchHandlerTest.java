package com.cma.nodegateway.app;

import com.cma.node.v1.MetricBatch;
import com.cma.node.v1.MetricPoint;
import com.cma.node.v1.NodeMessage;
import com.cma.nodegateway.domain.NodeMetricSink;
import com.cma.nodegateway.domain.NodeRecord;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricBatchHandlerTest {

    @Test
    void supportsOnlyMetricBatchAndMapsAllFields() {
        AtomicReference<List<NodeMetricSink.MetricPointReport>> captured = new AtomicReference<>();
        NodeMetricSink sink = (node, points) -> {
            captured.set(points);
            return points.size();
        };
        MetricBatchHandler handler = new MetricBatchHandler(sink);

        assertTrue(handler.supports(NodeMessage.BodyCase.METRIC_BATCH));
        assertFalse(handler.supports(NodeMessage.BodyCase.HOST_BATCH));

        NodeRecord node = new NodeRecord(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "collect", "node-1", "v1", null, null, null, null, 0L, null);
        long ts = Instant.parse("2026-12-20T10:00:00Z").getEpochSecond();
        NodeMessage msg = NodeMessage.newBuilder()
                .setSeq(42)
                .setMetricBatch(MetricBatch.newBuilder()
                        .addPoints(MetricPoint.newBuilder()
                                .setHostIp("10.0.0.1")
                                .setMetric("cpu")
                                .setTs(ts)
                                .setAvg(21.5)
                                .setMax(48.0)
                                .build()))
                .build();
        handler.handle(node, msg);

        List<NodeMetricSink.MetricPointReport> list = captured.get();
        assertEquals(1, list.size());
        NodeMetricSink.MetricPointReport p = list.get(0);
        assertEquals("10.0.0.1", p.hostIp());
        assertEquals("cpu", p.metric());
        assertEquals(Instant.ofEpochSecond(ts), p.ts());
        assertEquals(21.5, p.avg());
        assertEquals(48.0, p.max());
    }
}
