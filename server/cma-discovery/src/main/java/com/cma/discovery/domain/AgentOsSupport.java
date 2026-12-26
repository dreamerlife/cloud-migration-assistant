package com.cma.discovery.domain;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PRD 3.2.2 轻量 Agent 操作系统支持范围判定。
 * 不支持：CentOS 6 及更早、RHEL 6 及更早、Windows Server 2008 R2 及更早、所有 32 位系统。
 */
public final class AgentOsSupport {

    /** 主机标记：依赖不完整（无 eBPF 回退轮询等）。 */
    public static final String FLAG_INCOMPLETE_DEPENDENCY = "依赖不完整";

    private static final Pattern MAJOR_VERSION = Pattern.compile("\\d+");
    private static final Set<String> ARCH_32_BIT = Set.of(
            "i386", "i486", "i586", "i686", "x86", "32", "32-bit", "32bit", "32 位", "32位",
            "ia32", "arm", "armv6", "armv7", "armv7l");

    private AgentOsSupport() {}

    public record SupportResult(boolean supported, String reason) {
        public static SupportResult ok() {
            return new SupportResult(true, null);
        }

        public static SupportResult unsupported(String reason) {
            return new SupportResult(false, reason);
        }
    }

    public static SupportResult check(String osName, String osVersion, String arch) {
        String normArch = norm(arch);
        if (!normArch.isEmpty() && ARCH_32_BIT.contains(normArch)) {
            return SupportResult.unsupported("不支持 32 位系统架构：" + arch);
        }
        String normName = norm(osName);
        String normVer = norm(osVersion);
        String combined = (normName + " " + normVer).trim();
        if (combined.isEmpty()) {
            return SupportResult.ok();
        }

        if (combined.contains("centos")) {
            Integer major = firstMajor(normVer);
            if (major == null) {
                major = majorAfter(combined, "centos");
            }
            if (major != null && major <= 6) {
                return SupportResult.unsupported("不支持安装 Agent 的系统为 " + display(osName, osVersion));
            }
        }

        if (combined.contains("rhel") || combined.contains("red hat")) {
            Integer major = firstMajor(normVer);
            if (major == null && combined.contains("rhel")) {
                major = majorAfter(combined, "rhel");
            }
            if (major == null && combined.contains("red hat")) {
                major = majorAfter(combined, "red hat");
            }
            if (major != null && major <= 6) {
                return SupportResult.unsupported("不支持安装 Agent 的系统为 " + display(osName, osVersion));
            }
        }

        if (combined.contains("windows")) {
            Integer year = windowsServerYear(combined);
            if ((year != null && year <= 2008) || normVer.equals("6.2") || normVer.startsWith("6.2.")) {
                return SupportResult.unsupported("不支持安装 Agent 的系统为 " + display(osName, osVersion));
            }
        }

        return SupportResult.ok();
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static String display(String osName, String osVersion) {
        String a = osName == null ? "" : osName.trim();
        String b = osVersion == null ? "" : osVersion.trim();
        return (a + " " + b).trim();
    }

    private static Integer firstMajor(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        Matcher m = MAJOR_VERSION.matcher(s);
        return m.find() ? Integer.parseInt(m.group()) : null;
    }

    private static Integer majorAfter(String s, String marker) {
        int idx = s.indexOf(marker);
        if (idx < 0) {
            return null;
        }
        return firstMajor(s.substring(idx + marker.length()));
    }

    private static Integer windowsServerYear(String s) {
        int idx = s.indexOf("server");
        if (idx >= 0) {
            Integer y = firstMajor(s.substring(idx + "server".length()));
            if (y != null && y >= 1990 && y <= 2100) {
                return y;
            }
        }
        return firstMajor(s);
    }
}
