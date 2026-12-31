package com.cma.discovery.domain;

import java.util.UUID;

/** 资源清单筛选条件（T2-11）：关键字（主机名/IP/操作系统）、来源、应用、标签、运行状态与 Agent 状态。 */
public record HostFilter(String keyword, HostSource source, UUID appId, String tag,
                         HostPowerStatus powerStatus, String agentStatus) {

    public static final String NO_AGENT = "none";

    public static HostFilter empty() {
        return new HostFilter(null, null, null, null, null, null);
    }
}
