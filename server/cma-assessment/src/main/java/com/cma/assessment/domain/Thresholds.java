package com.cma.assessment.domain;

/** PRD 3.3.1 与 E-02 的默认参数，二期可按项目修改（E-15） */
public record Thresholds(double idleCpu, double idleMem, int idleMinDays, double cpuHeadroom, double memHeadroom) {

    public static final Thresholds DEFAULT = new Thresholds(5, 20, 7, 0.70, 0.80);
}
