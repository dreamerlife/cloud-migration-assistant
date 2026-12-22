package com.cma.discovery.domain;

import com.cma.common.BizException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static com.cma.discovery.domain.SamplingLifecycle.Status;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SamplingLifecycleTest {
    private static final Instant START = Instant.parse("2026-12-22T02:00:00Z");

    @Test
    void offlineGrantIsAbsoluteAndExpiresAtExactlyNinetyMinutes() {
        var job = SamplingLifecycle.start(START, 14);
        assertEquals(Status.PENDING, job.status());
        assertEquals(START.plusSeconds(5400), job.authorizedUntil());
        assertFalse(job.canSample(START.minusSeconds(1)));
        assertTrue(job.canSample(START.plusSeconds(5399)));
        assertFalse(job.canSample(START.plusSeconds(5400)));
        assertEquals(Status.DEGRADED, job.at(START.plusSeconds(5400)).status());
        assertThrows(BizException.class, () -> new SamplingLifecycle(Status.PENDING, 1, START,
                job.expiresAt(), START, START.plusSeconds(5401), null));
        var resumed = job.at(START.plusSeconds(5500)).renew(START.plusSeconds(5500));
        assertEquals(2, resumed.revision());
        assertTrue(resumed.canSample(START.plusSeconds(5501)));
        assertEquals(job.expiresAt(), resumed.expiresAt());
    }

    @Test
    void renewalIssuesANewRevisionOnlyWhenDue() {
        var job = SamplingLifecycle.start(START, 7);
        assertSame(job, job.renew(START.plusSeconds(1799)));
        var renewed = job.renew(START.plusSeconds(1800));
        assertEquals(2, renewed.revision());
        assertEquals(START.plusSeconds(7200), renewed.authorizedUntil());
        assertSame(renewed, renewed.renew(START.plusSeconds(1800)));
        assertSame(renewed, renewed.report(1, Status.RUNNING, START.plusSeconds(1900)));
        assertEquals(Status.RUNNING, renewed.report(2, Status.RUNNING, START.plusSeconds(1900)).status());
    }

    @Test
    void renewalsNeverExtendTheCollectionWindow() {
        for (int days : new int[]{7, 14, 30}) {
            var job = SamplingLifecycle.start(START, days);
            Instant end = START.plus(Duration.ofDays(days));
            assertEquals(end, job.expiresAt());
            assertSame(job, job.renew(START));
            var last = job.renew(end.minusSeconds(60));
            assertEquals(end, last.authorizedUntil());
            assertFalse(last.canSample(end));
            assertEquals(Status.COMPLETED, last.renew(end).status());
            assertEquals(Status.COMPLETED, last.at(end).at(end.plusSeconds(1)).status());
        }
        assertThrows(BizException.class, () -> SamplingLifecycle.start(START, 0));
    }

    @Test
    void stopSurvivesReconnectAndRequiresMatchingConfirmation() {
        var job = SamplingLifecycle.start(START, 7).report(1, Status.RUNNING, START);
        assertEquals(Status.DEGRADED, job.report(1, Status.DEGRADED, START).status());
        var stopping = job.stop(SamplingLifecycle.StopReason.PROJECT_ARCHIVED);
        assertEquals(Status.STOPPING, stopping.status());
        assertEquals(2, stopping.revision());
        assertFalse(stopping.canSample(START));
        assertSame(stopping, stopping.stop(SamplingLifecycle.StopReason.MANUAL));
        assertSame(stopping, stopping.renew(START.plusSeconds(30)));
        assertSame(stopping, stopping.report(1, Status.RUNNING, START));
        assertSame(stopping, stopping.report(2, Status.RUNNING, START));
        assertThrows(BizException.class, () -> stopping.report(3, Status.STOPPED, START));
        var stopped = stopping.report(2, Status.STOPPED, START);
        assertEquals(Status.STOPPED, stopped.status());
        assertSame(stopped, stopped.report(2, Status.RUNNING, START));
        assertSame(stopped, stopped.renew(START.plusSeconds(60)));
        assertEquals(SamplingLifecycle.StopReason.PROJECT_ARCHIVED, stopped.stopReason());
    }

    @Test
    void lateReportsCannotResumeAnExpiredGrantOrFailedJob() {
        var job = SamplingLifecycle.start(START, 30);
        assertEquals(Status.DEGRADED, job.report(1, Status.RUNNING, START.plusSeconds(5401)).status());
        assertThrows(BizException.class, () -> job.report(1, Status.COMPLETED, START));
        assertThrows(BizException.class, () -> job.report(1, Status.STOPPED, START));
        var failed = job.report(1, Status.FAILED, START);
        assertFalse(failed.canSample(START));
        assertSame(failed, failed.stop(SamplingLifecycle.StopReason.AGENT_TAKEOVER));
        assertSame(failed, failed.report(1, Status.RUNNING, START));
    }
}
