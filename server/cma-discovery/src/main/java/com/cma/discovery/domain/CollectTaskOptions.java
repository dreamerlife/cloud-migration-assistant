package com.cma.discovery.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;

import java.util.List;
import java.util.Map;

/**
 * 采集任务选项（T2-07，对应 {@code collect_task.options}）：
 * 只保存凭据别名和绑定版本，凭据本身由节点 vault 加密保存。
 */
public record CollectTaskOptions(String credentialAlias, List<CollectTaskJumpHost> jumpHosts, List<String> items,
                                 int perfDays, int concurrency, boolean samplingEnabled,
                                 Map<String, String> credentialVersions) {

    /** PRD P-01：采集周期 7/14/30 天，默认 14 天 */
    public static final int DEFAULT_PERF_DAYS = 14;
    public static final int DEFAULT_CONCURRENCY = 50;

    /** 云同步、Agent 安装和回退任务的周期不授权持续采样。 */
    public CollectTaskOptions(String credentialAlias, List<CollectTaskJumpHost> jumpHosts, List<String> items,
                              int perfDays, int concurrency) {
        this(credentialAlias, jumpHosts, items, perfDays, concurrency, false, Map.of());
    }

    public static void requirePeriod(int days) {
        if (days != 7 && days != 14 && days != 30) {
            String message = "取值为 7、14 或 30";
            throw new BizException(ErrorCode.BAD_REQUEST, message, List.of(new FieldViolation("perfDays", message)));
        }
    }

    public CollectTaskOptions {
        credentialVersions = credentialVersions == null ? Map.of() : Map.copyOf(credentialVersions);
        jumpHosts = jumpHosts == null ? List.of() : List.copyOf(jumpHosts);
        items = items == null ? List.of() : List.copyOf(items);
    }
}
