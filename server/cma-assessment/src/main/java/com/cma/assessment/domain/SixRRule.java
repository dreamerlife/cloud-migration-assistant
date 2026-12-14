package com.cma.assessment.domain;

/** PRD 3.5.1：按顺序判定，命中即停止 */
public final class SixRRule {

    public record Result(Strategy strategy, String reason) {}

    private final Thresholds t;

    public SixRRule(Thresholds t) { this.t = t; }

    public Result evaluate(HostFacts h) {
        if (!h.collected()) return new Result(Strategy.PENDING, "采集失败或未采集");
        if (isIdle(h)) return new Result(Strategy.RETIRE,
                "近 " + h.collectedDays() + " 天 CPU P95 " + h.cpuP95() + "%、内存 P95 " + h.memP95() + "%，长期闲置");
        if (h.runsFlexLm()) return new Result(Strategy.RETAIN, "运行 FlexLM 许可服务（lmgrd）");
        if (h.appSaasReplace()) return new Result(Strategy.REPURCHASE, "所属应用使用 SaaS 替代");
        switch (h.role()) {
            case DATABASE, CACHE, FILE -> { return new Result(Strategy.REPLATFORM, "主机角色为数据库、缓存或文件服务"); }
            default -> { return new Result(Strategy.REHOST, "原样迁移到云主机"); }
        }
    }

    public boolean isIdle(HostFacts h) {
        return h.collectedDays() >= t.idleMinDays() && h.cpuP95() < t.idleCpu() && h.memP95() < t.idleMem();
    }
}
