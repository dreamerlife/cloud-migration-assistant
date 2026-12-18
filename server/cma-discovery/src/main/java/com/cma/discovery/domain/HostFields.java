package com.cma.discovery.domain;

/**
 * 从单个来源的采集结果中提取出的主机字段（T2-08，字段合同见 docs/protocol/node-v1.md）。
 * 未采集或无效的字段为 null，合并时不会清空已有值。
 */
public record HostFields(String hostname, String osName, String osVersion, Integer vcpu, Integer memGb) {

    public HostFields {
        hostname = HostNames.normalize(hostname);
        osName = HostNames.truncate(osName, HostNames.MAX_OS_LENGTH);
        osVersion = HostNames.truncate(osVersion, HostNames.MAX_OS_LENGTH);
        if (vcpu != null && vcpu <= 0) {
            vcpu = null;
        }
        if (memGb != null && memGb <= 0) {
            memGb = null;
        }
    }

    public static HostFields empty(String fallbackHostname) {
        return new HostFields(fallbackHostname, null, null, null, null);
    }
}
