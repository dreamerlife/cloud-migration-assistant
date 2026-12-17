package com.cma.discovery.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.FieldViolation;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 采集目标解析（T2-07，D-01）：把用户输入的 IP / CIDR / 主机名展开、校验、去重，
 * 单个任务最多 500 个地址（展开去重后仍超过返回 40002 {@code TOO_MANY_TARGETS}）。
 *
 * <ul>
 *   <li>IPv4 / IPv6 字面量按规范形式入库；</li>
 *   <li>IPv4 CIDR 前缀 ≤ 30 时排除网络地址与广播地址（/31、/32 按 RFC 3021 保留全部地址）；</li>
 *   <li>IPv6 CIDR 展开全部地址，但前缀过短导致数量超过 500 时直接拒绝；</li>
 *   <li>主机名按 RFC 1123 校验（允许单标签内部主机名，统一小写并去掉末尾点）。</li>
 * </ul>
 */
public final class TargetResolver {

    public static final int MAX_TARGETS = 500;

    private static final Pattern HOSTNAME = Pattern.compile(
            "^(?=.{1,253}$)[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
                    + "(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$");
    private static final Pattern PORT = Pattern.compile("^\\d{1,5}$");

    private TargetResolver() {}

    public static List<String> resolve(List<String> rawTargets) {
        if (rawTargets == null || rawTargets.isEmpty()) {
            throw invalid("targets", "不能为空");
        }
        Set<String> resolved = new LinkedHashSet<>();
        for (String raw : rawTargets) {
            if (raw == null) {
                continue;
            }
            String value = raw.trim();
            if (value.isEmpty()) {
                continue;
            }
            if (value.indexOf(' ') >= 0 || value.indexOf('\t') >= 0 || value.indexOf('\n') >= 0) {
                throw invalid("targets", "地址格式不正确：" + abbreviate(value));
            }
            if (value.contains("/")) {
                expandCidr(value, resolved);
            } else if (IpAddresses.isIpLiteral(value)) {
                addTarget(resolved, IpAddresses.normalizeIp(value));
            } else if (IpAddresses.looksLikeIp(value)) {
                throw invalid("targets", "地址格式不正确：" + abbreviate(value));
            } else {
                addTarget(resolved, normalizeHostname(value));
            }
        }
        if (resolved.isEmpty()) {
            throw invalid("targets", "不能为空");
        }
        return List.copyOf(resolved);
    }

    /**
     * 校验并规范化跳板机地址（{@code host} 或 {@code host:port}，默认端口 22 由节点补齐）。
     * IPv6 带端口须使用 {@code [addr]:port} 形式；不带端口时保留原始 IPv6 文本。
     */
    public static String normalizeJumpHostAddress(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw invalid("jumpHosts", "跳板机地址不能为空");
        }
        if (value.startsWith("[")) {
            int close = value.indexOf(']');
            if (close < 0) {
                throw invalid("jumpHosts", "跳板机地址格式不正确：" + abbreviate(value));
            }
            String host = value.substring(1, close);
            if (!IpAddresses.isIpv6Literal(host)) {
                throw invalid("jumpHosts", "跳板机地址格式不正确：" + abbreviate(value));
            }
            String rest = value.substring(close + 1);
            String normalized = IpAddresses.normalizeIp(host);
            if (rest.isEmpty()) {
                return "[" + normalized + "]";
            }
            if (!rest.startsWith(":")) {
                throw invalid("jumpHosts", "跳板机地址格式不正确：" + abbreviate(value));
            }
            return "[" + normalized + "]:" + parsePort(rest.substring(1), "jumpHosts");
        }
        int colon = value.indexOf(':');
        if (colon < 0) {
            return normalizeHost(value, "jumpHosts");
        }
        if (value.indexOf(':', colon + 1) >= 0) {
            if (!IpAddresses.isIpv6Literal(value)) {
                throw invalid("jumpHosts", "跳板机地址格式不正确：" + abbreviate(value));
            }
            return IpAddresses.normalizeIp(value);
        }
        String host = normalizeHost(value.substring(0, colon), "jumpHosts");
        return host + ":" + parsePort(value.substring(colon + 1), "jumpHosts");
    }

    private static void expandCidr(String value, Set<String> resolved) {
        int slash = value.indexOf('/');
        if (slash <= 0 || slash != value.lastIndexOf('/')) {
            throw invalid("targets", "网段格式不正确：" + abbreviate(value));
        }
        String address = value.substring(0, slash);
        String prefixText = value.substring(slash + 1);
        if (!prefixText.matches("\\d{1,3}")) {
            throw invalid("targets", "网段前缀不正确：" + abbreviate(value));
        }
        int prefix = Integer.parseInt(prefixText);
        if (IpAddresses.isIpv4Literal(address)) {
            expandIpv4Cidr(address, prefix, value, resolved);
            return;
        }
        if (IpAddresses.isIpv6Literal(address)) {
            expandIpv6Cidr(address, prefix, value, resolved);
            return;
        }
        throw invalid("targets", "网段格式不正确：" + abbreviate(value));
    }

    private static void expandIpv4Cidr(String address, int prefix, String original, Set<String> resolved) {
        if (prefix < 0 || prefix > 32) {
            throw invalid("targets", "网段前缀不正确：" + abbreviate(original));
        }
        long total = 1L << (32 - prefix);
        long usable = prefix <= 30 ? total - 2 : total;
        if (usable > MAX_TARGETS) {
            throw new BizException(ErrorCode.TOO_MANY_TARGETS);
        }
        long mask = prefix == 0 ? 0 : (0xFFFF_FFFFL << (32 - prefix)) & 0xFFFF_FFFFL;
        long base = IpAddresses.ipv4ToLong(address) & mask;
        long start = base + (prefix <= 30 ? 1 : 0);
        long end = base + total - (prefix <= 30 ? 2 : 1);
        for (long ip = start; ip <= end; ip++) {
            addTarget(resolved, IpAddresses.longToIpv4(ip));
        }
    }

    private static void expandIpv6Cidr(String address, int prefix, String original, Set<String> resolved) {
        if (prefix < 0 || prefix > 128) {
            throw invalid("targets", "网段前缀不正确：" + abbreviate(original));
        }
        int hostBits = 128 - prefix;
        if (hostBits > 8) {
            throw new BizException(ErrorCode.TOO_MANY_TARGETS);
        }
        byte[] base;
        try {
            base = InetAddress.getByName(address).getAddress();
        } catch (UnknownHostException e) {
            throw invalid("targets", "网段格式不正确：" + abbreviate(original));
        }
        int fullBytes = prefix / 8;
        int remainingBits = prefix % 8;
        byte[] network = new byte[16];
        System.arraycopy(base, 0, network, 0, fullBytes);
        if (remainingBits > 0) {
            int mask = (0xFF << (8 - remainingBits)) & 0xFF;
            network[fullBytes] = (byte) (base[fullBytes] & mask);
        }
        int count = 1 << hostBits;
        for (int i = 0; i < count; i++) {
            // hostBits ≤ 8 且网络字节的主机位已清零，直接加在最后一个字节上不会进位溢出
            byte[] current = network.clone();
            current[15] = (byte) (network[15] + i);
            try {
                addTarget(resolved, InetAddress.getByAddress(current).getHostAddress());
            } catch (UnknownHostException e) {
                throw invalid("targets", "网段格式不正确：" + abbreviate(original));
            }
        }
    }

    private static void addTarget(Set<String> resolved, String target) {
        resolved.add(target);
        if (resolved.size() > MAX_TARGETS) {
            throw new BizException(ErrorCode.TOO_MANY_TARGETS);
        }
    }

    private static String normalizeHostname(String raw) {
        String value = raw.endsWith(".") ? raw.substring(0, raw.length() - 1) : raw;
        if (!HOSTNAME.matcher(value).matches()) {
            throw invalid("targets", "地址格式不正确：" + abbreviate(raw));
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private static String normalizeHost(String raw, String field) {
        String value = raw.trim();
        if (value.isEmpty()) {
            throw invalid(field, "地址不能为空");
        }
        if (IpAddresses.isIpLiteral(value)) {
            return IpAddresses.normalizeIp(value);
        }
        if (IpAddresses.looksLikeIp(value)) {
            throw invalid(field, "地址格式不正确：" + abbreviate(value));
        }
        String host = value.endsWith(".") ? value.substring(0, value.length() - 1) : value;
        if (!HOSTNAME.matcher(host).matches()) {
            throw invalid(field, "地址格式不正确：" + abbreviate(value));
        }
        return host.toLowerCase(Locale.ROOT);
    }

    private static int parsePort(String text, String field) {
        if (!PORT.matcher(text).matches()) {
            throw invalid(field, "端口格式不正确");
        }
        int port = Integer.parseInt(text);
        if (port < 1 || port > 65535) {
            throw invalid(field, "端口范围为 1 ~ 65535");
        }
        return port;
    }

    private static BizException invalid(String field, String message) {
        return new BizException(ErrorCode.BAD_REQUEST, message, List.of(new FieldViolation(field, message)));
    }

    private static String abbreviate(String value) {
        return value.length() <= 64 ? value : value.substring(0, 64) + "…";
    }
}
