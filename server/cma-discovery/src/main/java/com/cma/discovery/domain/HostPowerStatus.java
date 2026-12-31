package com.cma.discovery.domain;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** 最近一次云实例快照的生命周期状态，查询与筛选共用同一组厂商取值。 */
public enum HostPowerStatus {
    RUNNING("running", "active"),
    STOPPED("stopped", "shutoff"),
    STARTING("starting", "powering-on"),
    STOPPING("stopping", "powering-off"),
    RESTARTING("reboot", "hard_reboot", "rebooting", "restarting"),
    CREATING("pending", "build", "creating"),
    ERROR("error", "launch_failed"),
    UNKNOWN,
    NONE;

    private final List<String> cloudValues;

    HostPowerStatus(String... cloudValues) {
        this.cloudValues = List.of(cloudValues);
    }

    @JsonValue
    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    public List<String> cloudValues() {
        return cloudValues;
    }

    public static Optional<HostPowerStatus> parse(String code) {
        return Arrays.stream(values()).filter(status -> status.code().equalsIgnoreCase(code)).findFirst();
    }

    public static HostPowerStatus fromCloud(String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        String value = raw.trim().toLowerCase(Locale.ROOT);
        return Arrays.stream(values()).filter(status -> status.cloudValues.contains(value))
                .findFirst().orElse(UNKNOWN);
    }
}
