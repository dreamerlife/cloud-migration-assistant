package com.cma.assessment.domain;

/** 评估输入：一台主机的采集结果与统计值 */
public record HostFacts(
        String hostId,
        boolean collected,          // false：采集失败或未采集
        int vcpu,
        int memGb,
        double cpuP95,              // 0–100
        double memP95,              // 0–100
        int collectedDays,
        boolean runsFlexLm,         // 进程 lmgrd
        boolean appSaasReplace,     // 所属应用标记为"使用 SaaS 替代"
        HostRole role) {

    public enum HostRole { DATABASE, CACHE, FILE, APP, WEB, UNKNOWN }
}
