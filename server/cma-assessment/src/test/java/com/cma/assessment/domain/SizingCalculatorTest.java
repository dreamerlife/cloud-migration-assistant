package com.cma.assessment.domain;

import com.cma.cloud.api.Family;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SizingCalculatorTest {

    private final SizingCalculator calc = new SizingCalculator(Thresholds.DEFAULT);

    @Test
    void downsizeIdleish() {
        // 8C16G，CPU P95 20%，内存 P95 40% → 需 2.29 核、8 GB → 4C8G 计算型
        var s = calc.calculate(8, 16, 20, 40);
        assertEquals(4, s.vcpu());
        assertEquals(8, s.memGb());
        assertEquals(Family.COMPUTE, s.family());
    }

    @Test
    void upsizeHot() {
        // 8C16G，CPU P95 91%，内存 P95 82% → 需 10.4 核、16.4 GB → 16C32G 计算型
        var s = calc.calculate(8, 16, 91, 82);
        assertEquals(16, s.vcpu());
        assertEquals(32, s.memGb());
    }

    @Test
    void memoryHeavy() {
        // 4C32G，CPU P95 30%，内存 P95 90% → 需 1.7 核、36 GB → 8C64G 内存型
        var s = calc.calculate(4, 32, 30, 90);
        assertEquals(8, s.vcpu());
        assertEquals(64, s.memGb());
        assertEquals(Family.MEMORY, s.family());
    }

    @Test
    void capped() {
        assertTrue(calc.calculate(64, 512, 99, 99).capped());
    }
}
