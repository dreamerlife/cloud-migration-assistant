package com.cma.discovery.domain;

import java.util.Locale;
import java.util.Optional;

/** 主机角色（T2-09，D-10）：由识别结果与采集数据推断，写入 host.roles（按枚举声明顺序存储）。 */
public enum HostRole {

    DATABASE("database"),
    CACHE("cache"),
    FILE("file"),
    WEB("web"),
    APP("app");

    private final String code;

    HostRole(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static Optional<HostRole> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (HostRole role : values()) {
            if (role.code.equals(normalized)) {
                return Optional.of(role);
            }
        }
        return Optional.empty();
    }
}
