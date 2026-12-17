package com.cma.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 采集任务状态词表（T2-07 定稿） */
class CollectTaskStatusTest {

    @Test
    void parsesAllDocumentedValues() {
        for (CollectTaskStatus status : CollectTaskStatus.values()) {
            assertEquals(status, CollectTaskStatus.parse(status.value()));
        }
        assertEquals(CollectTaskStatus.PENDING, CollectTaskStatus.parse(" pending "));
    }

    @Test
    void classifiesTerminalAndReportableStates() {
        assertFalse(CollectTaskStatus.PENDING.terminal());
        assertFalse(CollectTaskStatus.RUNNING.terminal());
        assertTrue(CollectTaskStatus.COMPLETED.terminal());
        assertTrue(CollectTaskStatus.FAILED.terminal());
        assertTrue(CollectTaskStatus.CANCELLED.terminal());
        assertTrue(CollectTaskStatus.STOPPED.terminal());

        assertFalse(CollectTaskStatus.PENDING.reportable());
        assertTrue(CollectTaskStatus.RUNNING.reportable());
        assertTrue(CollectTaskStatus.COMPLETED.reportable());
        assertTrue(CollectTaskStatus.FAILED.reportable());
        assertTrue(CollectTaskStatus.CANCELLED.reportable());
        assertFalse(CollectTaskStatus.STOPPED.reportable());
    }

    @Test
    void rejectsUnknownOrMissingValues() {
        assertThrows(IllegalArgumentException.class, () -> CollectTaskStatus.parse(null));
        assertThrows(IllegalArgumentException.class, () -> CollectTaskStatus.parse("succeeded"));
    }
}
