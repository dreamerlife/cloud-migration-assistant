package com.cma.perf.domain;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** 按租户与项目边界解析 host_ip -> host_id（防跨租户/跨项目污染） */
public interface MetricHostLookup {

    Map<String, UUID> resolveHostIdsByIp(UUID tenantId, UUID projectId, Collection<String> hostIps);
}
