package com.cma.perf.domain;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HostFlagEvaluatorTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 20);
    private final OsLifecycleCatalog catalog = OsLifecycleCatalog.loadDefault();
    private final HostFlagEvaluator evaluator = new HostFlagEvaluator(catalog);

    @Test
    void osLifecycleCoversPrdMainstreamSystemsAndMatchesAliases() {
        assertTrue(catalog.size() >= 24);
        // 已停止维护
        assertTrue(catalog.isEndOfLife("CentOS Linux", "7.9.2009", TODAY));
        assertTrue(catalog.isEndOfLife("CentOS", "6.10", TODAY));
        assertTrue(catalog.isEndOfLife("Red Hat Enterprise Linux", "7.9", TODAY));
        assertTrue(catalog.isEndOfLife("Ubuntu", "20.04.6 LTS", TODAY));
        assertTrue(catalog.isEndOfLife("Debian", "10", TODAY));
        assertTrue(catalog.isEndOfLife("Microsoft Windows Server", "2012 R2 Datacenter", TODAY));
        assertTrue(catalog.isEndOfLife("Microsoft Windows Server", "2008 R2", TODAY));
        // 真实 Windows 采集字段形态：os_name=Caption（含产品年份）、os_version=Version（6.3.9600）
        assertTrue(catalog.isEndOfLife("Microsoft Windows Server 2012 R2 Standard", "6.3.9600", TODAY));
        assertTrue(catalog.isEndOfLife("Microsoft Windows Server 2008 R2 Datacenter", "6.1.7601", TODAY));
        assertTrue(catalog.isEndOfLife("openEuler", "20.03 LTS", TODAY));
        // 仍在维护
        assertFalse(catalog.isEndOfLife("RHEL", "9.4", TODAY));
        assertFalse(catalog.isEndOfLife("Ubuntu", "24.04", TODAY));
        assertFalse(catalog.isEndOfLife("Debian", "12", TODAY));
        assertFalse(catalog.isEndOfLife("Windows Server", "2022", TODAY));
        assertFalse(catalog.isEndOfLife("Microsoft Windows Server 2022 Standard", "10.0.20348", TODAY));
        assertFalse(catalog.isEndOfLife("Rocky Linux", "9.4", TODAY));
        assertFalse(catalog.isEndOfLife("AlmaLinux", "8.10", TODAY));
        assertFalse(catalog.isEndOfLife("银河麒麟", "V10 SP3", TODAY));
        assertFalse(catalog.isEndOfLife("统信 UOS", "V20", TODAY));
    }

    @Test
    void idleRequires7FullDaysAndLowCpuAndMem() {
        // 仅 6 天 -> 不标闲置
        List<String> sixDays = evaluator.evaluate(new HostFlagEvaluator.Input(
                2.0, 10.0, 30.0, 6.0, "Ubuntu", "24.04", false, List.of(), false), TODAY);
        assertFalse(sixDays.contains("闲置"));

        // 满 7 天且 CPU < 5%, MEM < 20% -> 闲置
        List<String> idle = evaluator.evaluate(new HostFlagEvaluator.Input(
                4.9, 19.9, 30.0, 7.0, "Ubuntu", "24.04", false, List.of(), false), TODAY);
        assertEquals(List.of("闲置"), idle);

        // CPU = 5.0 边界 -> 不标闲置
        List<String> cpuEdge = evaluator.evaluate(new HostFlagEvaluator.Input(
                5.0, 10.0, 30.0, 14.0, "Ubuntu", "24.04", false, List.of(), false), TODAY);
        assertFalse(cpuEdge.contains("闲置"));
    }

    @Test
    void highLoadAndDiskBottleneckBoundaries() {
        // 低于阈值 -> 无标签
        List<String> normal = evaluator.evaluate(new HostFlagEvaluator.Input(
                79.9, 84.9, 79.9, 14.0, "Ubuntu", "24.04", false, List.of(), false), TODAY);
        assertTrue(normal.isEmpty());

        // CPU = 80.0% 边界 -> 高负载
        List<String> cpuHigh = evaluator.evaluate(new HostFlagEvaluator.Input(
                80.0, 50.0, 40.0, 14.0, "Ubuntu", "24.04", false, List.of(), false), TODAY);
        assertTrue(cpuHigh.contains("高负载"));
        assertFalse(cpuHigh.contains("磁盘瓶颈"));

        // MEM = 85.0% & Disk = 80.0% -> 高负载 + 磁盘瓶颈
        List<String> both = evaluator.evaluate(new HostFlagEvaluator.Input(
                20.0, 85.0, 80.0, 14.0, "Ubuntu", "24.04", false, List.of(), false), TODAY);
        assertEquals(List.of("高负载", "磁盘瓶颈"), both);
    }

    @Test
    void preservesExternalStatusFlagsAndSupportsAllNineFlagsCoexisting() {
        // 保留既有 依赖不完整 / 未采集 / 清单外 / 采集失败，并叠加 4 个计算标签
        List<String> existing = List.of("依赖不完整", "未采集", "清单外", "采集失败", "闲置");
        List<String> flags = evaluator.evaluate(new HostFlagEvaluator.Input(
                88.0, 40.0, 92.0, 14.0, "CentOS", "7", true, existing, null), TODAY);
        assertEquals(List.of(
                "高负载", "磁盘瓶颈", "系统停止维护", "未归属应用",
                "依赖不完整", "未采集", "清单外", "采集失败"), flags);

        // 显式 lastCollectFailed=false 时移除 采集失败，但仍保留其余 3 个外部标签
        List<String> cleared = evaluator.evaluate(new HostFlagEvaluator.Input(
                30.0, 40.0, 40.0, 14.0, "Ubuntu", "24.04", false,
                List.of("依赖不完整", "未采集", "清单外", "采集失败"), false), TODAY);
        assertEquals(List.of("依赖不完整", "未采集", "清单外"), cleared);
    }
}
