package com.cma.discovery.domain;

import java.util.List;

/**
 * 采集任务选项（T2-07，对应 {@code collect_task.options}）：
 * 凭据别名只保存别名，明文凭据在节点 vault 中。
 */
public record CollectTaskOptions(String credentialAlias, List<CollectTaskJumpHost> jumpHosts, List<String> items,
                                 int perfDays, int concurrency) {

    public static final int DEFAULT_PERF_DAYS = 7;
    public static final int DEFAULT_CONCURRENCY = 50;

    public CollectTaskOptions {
        jumpHosts = jumpHosts == null ? List.of() : List.copyOf(jumpHosts);
        items = items == null ? List.of() : List.copyOf(items);
    }
}
