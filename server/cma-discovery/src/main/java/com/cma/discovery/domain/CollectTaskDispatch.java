package com.cma.discovery.domain;

import java.util.List;

/** 下发到节点的采集任务内容（对应协议 CollectTask；凭据只带别名） */
public record CollectTaskDispatch(String taskId, String projectId, String method, List<String> targets,
                                  String credentialAlias, List<CollectTaskJumpHost> jumpHosts, List<String> items,
                                  int perfDays, int concurrency, String operator, String installToken,
                                  boolean samplingEnabled) {

    public CollectTaskDispatch {
        targets = targets == null ? List.of() : List.copyOf(targets);
        jumpHosts = jumpHosts == null ? List.of() : List.copyOf(jumpHosts);
        items = items == null ? List.of() : List.copyOf(items);
    }

    /** 兼容普通采集任务（无 Agent 安装令牌） */
    public CollectTaskDispatch(String taskId, String projectId, String method, List<String> targets,
                               String credentialAlias, List<CollectTaskJumpHost> jumpHosts, List<String> items,
                               int perfDays, int concurrency, String operator) {
        this(taskId, projectId, method, targets, credentialAlias, jumpHosts, items, perfDays, concurrency, operator,
                null, false);
    }
}
