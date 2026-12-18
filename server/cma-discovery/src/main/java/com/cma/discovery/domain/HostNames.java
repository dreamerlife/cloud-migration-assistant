package com.cma.discovery.domain;

import java.util.Locale;

/** 主机名与主机文本字段规范化（T2-08）：主机名按大小写不敏感处理，统一小写并去掉末尾点。 */
public final class HostNames {

    public static final int MAX_HOSTNAME_LENGTH = 255;
    public static final int MAX_OS_LENGTH = 64;

    private HostNames() {}

    public static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        while (trimmed.endsWith(".")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return truncate(lower, MAX_HOSTNAME_LENGTH);
    }

    public static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}
