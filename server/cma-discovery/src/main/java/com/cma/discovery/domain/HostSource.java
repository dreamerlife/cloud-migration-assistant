package com.cma.discovery.domain;

import java.util.Locale;
import java.util.Optional;

/**
 * 主机数据来源统一枚举（T2-08，D-04）：HostRecord.source / host.sources / host.field_sources 均使用本枚举。
 * 字段取值优先级：Agent(1) > 无代理 SSH/WinRM(2) > 云 API(3) > 导入清单(4)，数值越小优先级越高。
 */
public enum HostSource {

    AGENT("agent", 1),
    SSH("ssh", 2),
    WINRM("winrm", 2),
    CLOUD_API("cloud_api", 3),
    IMPORT("import", 4);

    private final String code;
    private final int priority;

    HostSource(String code, int priority) {
        this.code = code;
        this.priority = priority;
    }

    public String code() {
        return code;
    }

    /** 数值越小优先级越高 */
    public int priority() {
        return priority;
    }

    /** 是否无代理采集（SSH / WinRM） */
    public boolean noAgent() {
        return this == SSH || this == WINRM;
    }

    /** 解析来源编码（忽略大小写与首尾空白）；空白或未知来源返回空 */
    public static Optional<HostSource> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        for (HostSource source : values()) {
            if (source.code.equals(normalized)) {
                return Optional.of(source);
            }
        }
        return Optional.empty();
    }
}
