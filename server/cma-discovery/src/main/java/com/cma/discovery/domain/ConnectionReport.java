package com.cma.discovery.domain;

import java.time.Instant;

/** 节点上报的一条网络连接（Connection） */
public record ConnectionReport(String srcIp, String dstIp, int dstPort, String process, Instant firstSeen,
                               Instant lastSeen, long count) {
}
