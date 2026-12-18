package com.cma.discovery.domain;

import java.util.List;

/**
 * 中间件/数据库识别依据（T2-09）：记录命中的进程、监听端口与版本来源，
 * 持久化到 host_middleware.evidence（JSONB）供主机详情展示与复核。
 */
public record MiddlewareEvidence(String processName, Integer pid, String args, List<Integer> ports,
                                 String versionSource, String versionPackage, String path) {

    public MiddlewareEvidence {
        ports = ports == null ? List.of() : List.copyOf(ports);
    }
}
