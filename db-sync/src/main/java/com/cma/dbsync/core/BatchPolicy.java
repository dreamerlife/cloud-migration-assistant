package com.cma.dbsync.core;

/** Decides when buffered changes should be committed to the target based on size and elapsed time. */
public record BatchPolicy(int batchSize, long commitIntervalMs) {

    public BatchPolicy {
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be >= 1");
        }
        if (commitIntervalMs < 1) {
            throw new IllegalArgumentException("commitIntervalMs must be >= 1");
        }
    }

    public boolean shouldCommit(int pendingRecords, long elapsedMs) {
        if (pendingRecords <= 0) {
            return false;
        }
        return pendingRecords >= batchSize || elapsedMs >= commitIntervalMs;
    }
}
