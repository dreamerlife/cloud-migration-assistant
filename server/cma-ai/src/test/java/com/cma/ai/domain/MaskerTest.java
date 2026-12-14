package com.cma.ai.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class MaskerTest {

    @Test
    void roundTrip() {
        Masker m = new Masker();
        m.maskHost("erp-db-01");
        String masked = m.mask("erp-db-01 (10.10.1.51) 连接 10.10.1.51:1521");
        assertFalse(masked.contains("10.10.1.51"));
        assertFalse(masked.contains("erp-db-01"));
        assertEquals("erp-db-01 (10.10.1.51) 连接 10.10.1.51:1521", m.unmask(masked));
    }
}
