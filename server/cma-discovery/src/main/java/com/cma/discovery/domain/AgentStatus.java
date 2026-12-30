package com.cma.discovery.domain;

/** 主机当前 Agent 状态（与 host.sources 的历史来源解耦）。 */
public final class AgentStatus {

    /** 已安装并收到过 Agent 上报 */
    public static final String INSTALLED = "installed";
    /** 已收到 stop 成功回执 */
    public static final String STOPPED = "stopped";
    /** 已收到 uninstall 成功回执 */
    public static final String UNINSTALLED = "uninstalled";

    private AgentStatus() {
    }

    public static boolean isKnown(String value) {
        return INSTALLED.equals(value) || STOPPED.equals(value) || UNINSTALLED.equals(value);
    }
}