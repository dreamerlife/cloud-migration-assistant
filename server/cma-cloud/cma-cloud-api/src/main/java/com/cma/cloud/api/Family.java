package com.cma.cloud.api;

/** 规格族：内存与 vCPU 之比 1:2 计算型、1:4 通用型、1:8 内存型（E-02） */
public enum Family {
    COMPUTE(2), GENERAL(4), MEMORY(8);

    private final int ratio;

    Family(int ratio) { this.ratio = ratio; }

    public int ratio() { return ratio; }

    public static Family ofRatio(int ratio) {
        for (Family f : values()) if (f.ratio == ratio) return f;
        throw new IllegalArgumentException("unsupported ratio: " + ratio);
    }
}
