package com.cma.project.domain;

import java.util.UUID;

/**
 * 停止项目下进行中的采集任务（PJ-02：归档后采集任务停止）。
 * 采集任务由 cma-discovery 实现（T2-07），本端口让项目模块不直接依赖其内部结构；
 * 状态词表以 T2-07 定稿为准，当前实现只把未结束的任务置为 stopped。
 */
public interface ActiveTaskStopper {

    /** 返回被停止的任务数 */
    int stopActiveTasks(UUID projectId);
}
