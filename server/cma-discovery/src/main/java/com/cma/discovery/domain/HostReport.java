package com.cma.discovery.domain;

import java.time.Instant;

/** 节点上报的一台主机采集结果（HostRecord） */
public record HostReport(String ip, String hostname, String source, String payloadJson, Instant collectedAt) {
}
