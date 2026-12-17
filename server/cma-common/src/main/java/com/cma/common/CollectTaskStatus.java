package com.cma.common;

/**
 * 采集任务状态词表（T2-07 定稿，对应 {@code collect_task.status}）。
 *
 * <ul>
 *   <li>{@code pending}：任务已创建并下发，等待节点上报 {@code running}；</li>
 *   <li>{@code running}：节点已开始执行；</li>
 *   <li>{@code completed}：节点完成采集（部分主机失败时仍为 completed，失败明细见 {@code failures}）；</li>
 *   <li>{@code failed}：节点全部主机失败或执行器无法运行；</li>
 *   <li>{@code cancelled}：用户取消或节点取消后上报；</li>
 *   <li>{@code stopped}：项目归档时由 {@code ActiveTaskStopper} 把未结束任务置为 stopped。</li>
 * </ul>
 * 终态为 {@code completed} / {@code failed} / {@code cancelled} / {@code stopped}。
 */
public enum CollectTaskStatus {

    PENDING("pending"),
    RUNNING("running"),
    COMPLETED("completed"),
    FAILED("failed"),
    CANCELLED("cancelled"),
    STOPPED("stopped");

    private final String value;

    CollectTaskStatus(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    /** 是否终态（不再接受节点进度更新，归档也不改动） */
    public boolean terminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED || this == STOPPED;
    }

    /** 节点上报可用的状态（pending/stopped 只能由控制台写入） */
    public boolean reportable() {
        return this == RUNNING || this == COMPLETED || this == FAILED || this == CANCELLED;
    }

    public static CollectTaskStatus parse(String value) {
        if (value == null) {
            throw new IllegalArgumentException("status is required");
        }
        for (CollectTaskStatus status : values()) {
            if (status.value.equals(value.trim())) {
                return status;
            }
        }
        throw new IllegalArgumentException("unknown collect task status: " + value);
    }
}
