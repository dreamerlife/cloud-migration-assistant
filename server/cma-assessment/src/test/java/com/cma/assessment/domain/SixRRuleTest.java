package com.cma.assessment.domain;

import org.junit.jupiter.api.Test;

import static com.cma.assessment.domain.HostFacts.HostRole.APP;
import static com.cma.assessment.domain.HostFacts.HostRole.CACHE;
import static com.cma.assessment.domain.HostFacts.HostRole.DATABASE;
import static com.cma.assessment.domain.HostFacts.HostRole.WEB;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SixRRuleTest {

    private final SixRRule rule = new SixRRule(Thresholds.DEFAULT);

    private HostFacts h(boolean ok, double cpu, double mem, int days, boolean lm, boolean saas, HostFacts.HostRole role) {
        return new HostFacts("h", ok, 8, 16, cpu, mem, days, lm, saas, role);
    }

    @Test
    void order() {
        assertEquals(Strategy.PENDING, rule.evaluate(h(false, 1, 1, 14, true, true, DATABASE)).strategy());
        assertEquals(Strategy.RETIRE, rule.evaluate(h(true, 3, 10, 14, true, true, DATABASE)).strategy());
        assertEquals(Strategy.REHOST, rule.evaluate(h(true, 3, 10, 6, false, false, APP)).strategy()); // 不足 7 天不判闲置
        assertEquals(Strategy.RETAIN, rule.evaluate(h(true, 40, 50, 14, true, true, DATABASE)).strategy());
        assertEquals(Strategy.REPURCHASE, rule.evaluate(h(true, 40, 50, 14, false, true, DATABASE)).strategy());
        assertEquals(Strategy.REPLATFORM, rule.evaluate(h(true, 40, 50, 14, false, false, CACHE)).strategy());
        assertEquals(Strategy.REHOST, rule.evaluate(h(true, 40, 50, 14, false, false, WEB)).strategy());
    }
}
