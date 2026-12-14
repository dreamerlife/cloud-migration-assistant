package com.cma.common;

import java.security.SecureRandom;
import java.util.UUID;

/**
 * 业务主键 UUIDv7（RFC 9562）：48 位毫秒时间戳 + 版本 7 + 12 位序号 + 变体 + 62 位随机数。
 * 同一毫秒内序号递增，进程内单调递增；时钟回拨时沿用上次时间戳，保证不倒序。
 */
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int SEQ_MAX = 0xFFF;
    /** 每毫秒序号起点取 [0, 0x3FF]，给同毫秒递增留出空间 */
    private static final int SEQ_SEED_BOUND = 0x400;

    private static long lastMillis = -1;
    private static int seq;

    private Ids() {}

    public static UUID uuidv7() { return next(System.currentTimeMillis()); }

    static synchronized UUID next(long nowMillis) {
        long millis = Math.max(nowMillis, lastMillis);
        if (millis == lastMillis) {
            seq++;
            if (seq > SEQ_MAX) {
                millis++;
                seq = RANDOM.nextInt(SEQ_SEED_BOUND);
            }
        } else {
            seq = RANDOM.nextInt(SEQ_SEED_BOUND);
        }
        lastMillis = millis;
        long msb = ((millis & 0xFFFF_FFFF_FFFFL) << 16) | 0x7000L | seq;
        long lsb = (RANDOM.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
        return new UUID(msb, lsb);
    }

    /** UUIDv7 中的毫秒时间戳 */
    public static long timestampMillis(UUID id) {
        if (id.version() != 7) {
            throw new IllegalArgumentException("not a UUIDv7: " + id);
        }
        return id.getMostSignificantBits() >>> 16;
    }
}
