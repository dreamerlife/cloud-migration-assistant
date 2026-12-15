package com.cma.dbsync.core;

import java.util.Map;

/** Serializable latency summary with a 1 ms resolution histogram for merging across restarts. */
public record LatencySnapshot(
        long count,
        long minMs,
        long maxMs,
        double meanMs,
        long p50Ms,
        long p95Ms,
        long p99Ms,
        long sumMs,
        Map<String, Long> histogram) {
}
