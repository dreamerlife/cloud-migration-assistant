package com.cma.perf.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MetricStatCalculatorTest {

    @Test
    void normalizesSupportedWindowsAndRejectsInvalid() {
        assertEquals(14, MetricWindow.normalize(0));
        assertEquals(14, MetricWindow.normalize(-1));
        assertEquals(7, MetricWindow.normalize(7));
        assertEquals(14, MetricWindow.normalize(14));
        assertEquals(30, MetricWindow.normalize(30));
        assertThrows(IllegalArgumentException.class, () -> MetricWindow.normalize(10));
    }

    @Test
    void computesSingleAndMultiPointStatsAccurately() {
        double[] single = {42.5};
        assertEquals(42.5, MetricStatCalculator.average(single), 1e-12);
        assertEquals(42.5, MetricStatCalculator.peak(single), 1e-12);
        assertEquals(42.5, MetricStatCalculator.percentileCont(single, 0.95), 1e-12);

        double[] seq = new double[20];
        for (int i = 0; i < 20; i++) {
            seq[i] = (i + 1) * 5.0; // 5..100
        }
        assertEquals(52.5, MetricStatCalculator.average(seq), 1e-12);
        assertEquals(100.0, MetricStatCalculator.peak(seq), 1e-12);
        // pos = 0.95 * 19 = 18.05 -> 95 + 0.05 * (100 - 95) = 95.25
        assertEquals(95.25, MetricStatCalculator.percentileCont(seq, 0.95), 1e-12);
    }

    @Test
    void rejectsEmptyInput() {
        assertThrows(IllegalArgumentException.class, () -> MetricStatCalculator.average(new double[0]));
        assertThrows(IllegalArgumentException.class, () -> MetricStatCalculator.peak(new double[0]));
        assertThrows(IllegalArgumentException.class, () -> MetricStatCalculator.percentileCont(new double[0], 0.95));
    }
}
