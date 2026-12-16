package com.cma.platform;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** 平台公共 Bean：统一 UTC 时钟 */
class PlatformConfigTest {

    @Test
    void providesUtcSystemClock() {
        Clock clock = new PlatformConfig().clock();

        assertNotNull(clock);
        assertEquals(ZoneOffset.UTC, clock.getZone());
        Instant now = clock.instant();
        assertEquals(now, now.atZone(ZoneOffset.UTC).toInstant());
    }
}
