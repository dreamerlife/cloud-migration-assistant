package com.cma.discovery.domain;

import java.util.List;

/** 节点上报的任务状态/进度（TaskEvent） */
public record TaskEventReport(String taskId, String status, int percent, List<CollectTaskFailure> failures) {

    public TaskEventReport {
        failures = failures == null ? List.of() : List.copyOf(failures);
    }
}
