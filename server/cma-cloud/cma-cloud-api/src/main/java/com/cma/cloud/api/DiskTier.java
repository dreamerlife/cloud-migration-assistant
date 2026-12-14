package com.cma.cloud.api;

/** 云盘档位：IOPS P95 ≤ 3000 基础，3001–20000 性能，> 20000 极速（E-06） */
public enum DiskTier {
    BASIC, PERFORMANCE, EXTREME;

    public static DiskTier ofIops(double iopsP95) {
        if (iopsP95 <= 3000) return BASIC;
        if (iopsP95 <= 20000) return PERFORMANCE;
        return EXTREME;
    }
}
