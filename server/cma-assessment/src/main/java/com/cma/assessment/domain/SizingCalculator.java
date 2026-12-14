package com.cma.assessment.domain;

import com.cma.cloud.api.Family;

/**
 * PRD E-02：
 * 所需 vCPU = 当前 vCPU × CPU P95 ÷ 70%；所需内存 = 当前内存 × 内存 P95 ÷ 80%；
 * 向上取整到 2/4/8/16/32/64 vCPU，内存按 1:2、1:4、1:8 取能满足需求的最小规格。
 */
public final class SizingCalculator {

    public record Size(Family family, int vcpu, int memGb, boolean capped) {}

    private static final int[] VCPU = {2, 4, 8, 16, 32, 64};
    private static final int[] RATIO = {2, 4, 8};

    private final Thresholds t;

    public SizingCalculator(Thresholds t) { this.t = t; }

    public Size calculate(int vcpu, int memGb, double cpuP95, double memP95) {
        double needCpu = vcpu * cpuP95 / 100.0 / t.cpuHeadroom();
        double needMem = memGb * memP95 / 100.0 / t.memHeadroom();
        for (int c : VCPU) {
            if (c < needCpu) continue;
            for (int r : RATIO) {
                if (c * r >= needMem) return new Size(Family.ofRatio(r), c, c * r, false);
            }
        }
        // 超出最大档：取 64 vCPU、1:8，标记为需要人工评估
        return new Size(Family.MEMORY, 64, 512, true);
    }
}
