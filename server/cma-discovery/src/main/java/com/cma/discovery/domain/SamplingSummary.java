package com.cma.discovery.domain;

import java.time.Instant;

/** 配置进度与逐主机采样状态分离。未分配作业时不推测运行状态或起止时间。 */
public record SamplingSummary(boolean enabled, Integer days, Instant startedAt, Instant expiresAt,
                              int pending, int running, int degraded, int stopping,
                              int completed, int stopped, int failed, int skipped) {

    public static SamplingSummary empty(CollectTaskOptions options) {
        return new SamplingSummary(options.samplingEnabled(), options.samplingEnabled() ? options.perfDays() : null,
                null, null, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    public int getTotal() {
        return pending + running + degraded + stopping + completed + stopped + failed;
    }

    public String getStatus() {
        if (stopping > 0) {
            return "stopping";
        }
        if (degraded > 0 || (failed > 0 && running + pending > 0)) {
            return "degraded";
        }
        if (running > 0) {
            return "running";
        }
        if (pending > 0) {
            return "pending";
        }
        if (failed > 0) {
            return "failed";
        }
        if (stopped > 0) {
            return "stopped";
        }
        return completed > 0 ? "completed" : null;
    }
}
