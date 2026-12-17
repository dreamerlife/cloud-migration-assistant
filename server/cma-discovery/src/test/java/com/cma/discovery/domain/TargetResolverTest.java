package com.cma.discovery.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** T2-07 采集目标解析：IP / CIDR / 主机名、去重、≤500、非法输入与跳板机地址 */
class TargetResolverTest {

    @Test
    void resolvesMixedTargetsNormalizesAndDeduplicatesPreservingOrder() {
        List<String> resolved = TargetResolver.resolve(List.of(
                " 10.0.0.2 ", "WEB-01.Example.COM.", "10.0.0.2", "", "  ", "10.0.0.3"));

        assertEquals(List.of("10.0.0.2", "web-01.example.com", "10.0.0.3"), resolved);
    }

    @Test
    void expandsIpv4CidrExcludingNetworkAndBroadcast() {
        assertEquals(List.of("192.168.1.1", "192.168.1.2"),
                TargetResolver.resolve(List.of("192.168.1.0/30")));
        assertEquals(254, TargetResolver.resolve(List.of("10.1.0.0/24")).size());
        assertEquals(List.of("10.0.0.0", "10.0.0.1"),
                TargetResolver.resolve(List.of("10.0.0.0/31")), "/31 保留全部地址");
        assertEquals(List.of("10.0.0.7"),
                TargetResolver.resolve(List.of("10.0.0.7/32")));
    }

    @Test
    void expandsIpv6LiteralAndCidr() {
        String loopback = IpAddresses.normalizeIp("::1");
        assertEquals(List.of(loopback), TargetResolver.resolve(List.of("::1")));

        List<String> expanded = TargetResolver.resolve(List.of("2001:db8::/126"));
        assertEquals(4, expanded.size());
        assertEquals(IpAddresses.normalizeIp("2001:db8::"), expanded.get(0));
        assertEquals(IpAddresses.normalizeIp("2001:db8::3"), expanded.get(3));
        assertEquals(256, TargetResolver.resolve(List.of("2001:db8::/120")).size());
    }

    @Test
    void rejectsMoreThan500TargetsWithTooManyTargetsCode() {
        BizException cidr = assertThrows(BizException.class,
                () -> TargetResolver.resolve(List.of("10.0.0.0/23")), "510 个可用地址超过 500");
        assertEquals(ErrorCode.TOO_MANY_TARGETS, cidr.errorCode());
        assertEquals(40002, cidr.code());

        BizException v6 = assertThrows(BizException.class,
                () -> TargetResolver.resolve(List.of("2001:db8::/119")), "512 个地址超过 500");
        assertEquals(ErrorCode.TOO_MANY_TARGETS, v6.errorCode());

        List<String> many = new ArrayList<>();
        for (int i = 0; i < 501; i++) {
            many.add("10.0." + (i / 250) + "." + (i % 250 + 1));
        }
        BizException explicit = assertThrows(BizException.class, () -> TargetResolver.resolve(many));
        assertEquals(ErrorCode.TOO_MANY_TARGETS, explicit.errorCode());
    }

    @Test
    void acceptsExactly500DistinctTargets() {
        List<String> targets = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            targets.add("10.1." + (i / 250) + "." + (i % 250 + 1));
        }
        assertEquals(500, TargetResolver.resolve(targets).size());
    }

    @Test
    void rejectsInvalidAddressesAndEmptyInput() {
        for (List<String> bad : List.<List<String>>of(
                List.of(), List.of(" ", ""), List.of("999.1.1.1"), List.of("10.0.0.01"),
                List.of("10.0.0.0/33"), List.of("10.0.0.0/abc"), List.of("10.0.0.0/24/1"),
                List.of("bad_host"), List.of("host name"), List.of("host;rm -rf /"),
                List.of("2001:db8:::1"))) {
            BizException error = assertThrows(BizException.class, () -> TargetResolver.resolve(bad),
                    "应拒绝: " + bad);
            assertEquals(ErrorCode.BAD_REQUEST, error.errorCode(), "应拒绝: " + bad);
        }
    }

    @Test
    void normalizesJumpHostAddress() {
        assertEquals("jump.example.com", TargetResolver.normalizeJumpHostAddress("JUMP.Example.com."));
        assertEquals("10.0.0.1:2222", TargetResolver.normalizeJumpHostAddress("10.0.0.1:2222"));
        assertEquals("10.0.0.1:22", TargetResolver.normalizeJumpHostAddress(" 10.0.0.1:022 "));
        assertEquals(IpAddresses.normalizeIp("::1"), TargetResolver.normalizeJumpHostAddress("::1"));
        assertEquals("[" + IpAddresses.normalizeIp("::1") + "]:2200",
                TargetResolver.normalizeJumpHostAddress("[::1]:2200"));
    }

    @Test
    void rejectsInvalidJumpHostAddress() {
        for (String bad : List.of("", " ", "host:0", "host:70000", "host:abc", "[::1", "[10.0.0.1]:22",
                "bad_host", "999.1.1.1:22", "a b:22")) {
            BizException error = assertThrows(BizException.class,
                    () -> TargetResolver.normalizeJumpHostAddress(bad), "应拒绝: " + bad);
            assertEquals(ErrorCode.BAD_REQUEST, error.errorCode());
            assertTrue(error.getMessage() != null && !error.getMessage().isBlank());
        }
    }
}
