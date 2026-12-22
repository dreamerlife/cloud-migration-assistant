package com.cma.discovery.domain;

/** 配置任务完成后未启动采样的目标及原因（collect_task.sampling_skips）。 */
public record SamplingSkip(String target, String reason) {

    public SamplingSkip {
        target = target == null ? "" : target;
        reason = reason == null ? "skipped" : reason;
    }
}
