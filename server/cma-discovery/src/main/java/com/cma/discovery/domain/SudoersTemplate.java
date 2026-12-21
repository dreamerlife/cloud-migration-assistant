package com.cma.discovery.domain;

import java.util.List;

/**
 * PRD 3.2.3 只读 sudoers 配置片段（D-07，T3-08）。
 * 仅授权四条只读命令，不含 shell 与任何写操作。
 */
public final class SudoersTemplate {

    public static final String FILENAME = "cma-readonly.sudoers";

    public static final List<String> COMMANDS = List.of(
            "ss -tunap",
            "netstat -tunap",
            "lsof -i -n -P",
            "cat /proc/*/cmdline"
    );

    public static final String CONTENT = String.join("\n",
            "# Cloud Migration Assistant - Read-only sudoers whitelist (PRD 3.2.3 / D-07)",
            "# Replace <cma_user> with the read-only SSH account used for discovery.",
            "# Grants ONLY the four read-only commands below; no shell or write operations.",
            "# Lists common absolute paths for CentOS/RHEL (/usr/sbin, /bin) and Ubuntu/openEuler (/usr/bin);",
            "# keep only the paths present on the target host if desired.",
            "Cmnd_Alias CMA_READONLY = /usr/sbin/ss -tunap, /usr/bin/ss -tunap, /bin/ss -tunap,"
                    + " /usr/sbin/netstat -tunap, /usr/bin/netstat -tunap, /bin/netstat -tunap,"
                    + " /usr/sbin/lsof -i -n -P, /usr/bin/lsof -i -n -P, /bin/lsof -i -n -P,"
                    + " /bin/cat /proc/*/cmdline, /usr/bin/cat /proc/*/cmdline",
            "<cma_user> ALL=(root) NOPASSWD: CMA_READONLY",
            ""
    );

    private SudoersTemplate() {
    }
}
