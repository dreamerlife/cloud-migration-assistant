package com.cma.discovery.domain;

import java.time.Instant;
import java.util.List;

/** 节点上报的一条网络连接（Connection） */
public record ConnectionReport(String srcIp, String dstIp, int dstPort, String process, Instant firstSeen,
                               Instant lastSeen, long count, String protocol, List<String> processArgs) {

    public ConnectionReport {
        processArgs = processArgs == null ? List.of() : List.copyOf(processArgs);
    }

    /** 兼容传统 SSH/WinRM 采集连接（无协议与启动参数） */
    public ConnectionReport(String srcIp, String dstIp, int dstPort, String process, Instant firstSeen,
                            Instant lastSeen, long count) {
        this(srcIp, dstIp, dstPort, process, firstSeen, lastSeen, count, "tcp", List.of());
    }
}
