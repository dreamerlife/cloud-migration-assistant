package com.cma.discovery.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class SamplingSummaryTest {
    @Test
    void emptyAndMixedStatesDistinguishConfigurationFromSampling() {
        var single = SamplingSummary.empty(new CollectTaskOptions("one", List.of(), List.of(), 14, 50));
        assertFalse(single.enabled());
        assertNull(single.days());
        assertNull(single.getStatus());
        assertEquals(0, single.getTotal());
        assertEquals("pending", new SamplingSummary(true, 14, null, null, 1, 0, 0, 0, 0, 0, 0, 0).getStatus());
        assertEquals("running", new SamplingSummary(true, 14, null, null, 0, 2, 0, 0, 1, 0, 0, 0).getStatus());
        var mixed = new SamplingSummary(true, 14, null, null, 0, 3, 0, 0, 1, 0, 2, 4);
        assertEquals(6, mixed.getTotal());
        assertEquals("degraded", mixed.getStatus());
        assertEquals("stopping", new SamplingSummary(true, 7, null, null, 0, 2, 1, 1, 0, 0, 0, 0).getStatus());
        assertEquals("failed", new SamplingSummary(true, 7, null, null, 0, 0, 0, 0, 1, 1, 1, 0).getStatus());
        assertEquals("stopped", new SamplingSummary(true, 7, null, null, 0, 0, 0, 0, 1, 1, 0, 0).getStatus());
        assertEquals("completed", new SamplingSummary(true, 7, null, null, 0, 0, 0, 0, 2, 0, 0, 0).getStatus());
    }
}
