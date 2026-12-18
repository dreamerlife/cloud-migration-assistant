package com.cma.discovery.domain;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/**
 * IP 地址字面量识别与规范化（T2-07）：用于采集目标解析、跳板机地址校验与节点上报主机/连接的落库。
 * 只接受 IPv4/IPv6 字面量，不做 DNS 解析，避免请求处理过程触发外部域名解析。
 */
public final class IpAddresses {

    private static final Pattern IPV4_LIKE = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern IPV4_OCTET = Pattern.compile("^(0|[1-9]\\d{0,2})$");

    private IpAddresses() {}

    /** 是否看起来像 IP（含非法写法，用于区分「写错的 IP」与「主机名」） */
    public static boolean looksLikeIp(String value) {
        return value != null && (IPV4_LIKE.matcher(value).matches() || value.contains(":"));
    }

    public static boolean isIpv4Literal(String value) {
        if (value == null || !IPV4_LIKE.matcher(value).matches()) {
            return false;
        }
        for (String octet : value.split("\\.")) {
            if (!IPV4_OCTET.matcher(octet).matches() || Integer.parseInt(octet) > 255) {
                return false;
            }
        }
        return true;
    }

    public static boolean isIpv6Literal(String value) {
        if (value == null || !value.contains(":") || value.indexOf('%') >= 0
                || value.indexOf('/') >= 0 || value.indexOf(' ') >= 0) {
            return false;
        }
        try {
            InetAddress address = InetAddress.getByName(value);
            return address instanceof java.net.Inet6Address;
        } catch (UnknownHostException e) {
            return false;
        }
    }

    public static boolean isIpLiteral(String value) {
        return isIpv4Literal(value) || isIpv6Literal(value);
    }

    /** 规范化 IP 字面量（IPv6 统一为 InetAddress 的规范文本）；非法时抛 IllegalArgumentException */
    public static String normalizeIp(String value) {
        if (isIpv4Literal(value)) {
            return value;
        }
        if (isIpv6Literal(value)) {
            try {
                return InetAddress.getByName(value).getHostAddress();
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("invalid IPv6 literal: " + value, e);
            }
        }
        throw new IllegalArgumentException("invalid IP literal: " + value);
    }

    static long ipv4ToLong(String value) {
        long result = 0;
        for (String octet : value.split("\\.")) {
            result = (result << 8) | Integer.parseInt(octet);
        }
        return result;
    }

    static String longToIpv4(long value) {
        return ((value >>> 24) & 0xFF) + "." + ((value >>> 16) & 0xFF) + "."
                + ((value >>> 8) & 0xFF) + "." + (value & 0xFF);
    }
}
