package com.cma.discovery.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** T2-08 主机合并规则：三来源合并、逐字段优先级、冲突不覆盖、同来源刷新、缺失补齐与来源枚举 */
class HostMergerTest {

    private static final UUID HOST_ID = UUID.randomUUID();
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();

    private static HostMerger.Candidate candidate(String ip, String hostname, String osName, String osVersion,
                                                  Integer vcpu, Integer memGb) {
        return new HostMerger.Candidate(ip, new HostFields(hostname, osName, osVersion, vcpu, memGb));
    }

    private static Host asHost(HostMerger.Merged merged) {
        return new Host(HOST_ID, TENANT, PROJECT, merged.ip(), merged.hostname(), merged.osName(),
                merged.osVersion(), merged.vcpu(), merged.memGb(), merged.sources(), merged.fieldSources(),
                merged.publicIps());
    }

    @Test
    void mergesThreeSourcesWithPriorityAndRecordsFieldSources() {
        HostMerger.Merged imported = HostMerger.merge(null, HostSource.IMPORT,
                candidate("10.0.0.20", "DB-01.", "import-os", "1.0", 2, 2));
        assertEquals("10.0.0.20", imported.ip());
        assertEquals("db-01", imported.hostname());
        assertEquals("import-os", imported.osName());
        assertEquals(2, imported.vcpu());
        assertEquals(List.of(HostSource.IMPORT), imported.sources());
        assertEquals(Map.of("ip", "import", "hostname", "import", "os_name", "import", "os_version", "import",
                "vcpu", "import", "mem_gb", "import"), imported.fieldSources());

        HostMerger.Merged withSsh = HostMerger.merge(asHost(imported), HostSource.SSH,
                candidate("10.0.0.20", "db-01", "centos", "7.9", 4, 8));
        assertEquals("centos", withSsh.osName());
        assertEquals("7.9", withSsh.osVersion());
        assertEquals(4, withSsh.vcpu());
        assertEquals(8, withSsh.memGb());
        assertEquals(List.of(HostSource.SSH, HostSource.IMPORT), withSsh.sources());
        assertEquals(Map.of("ip", "ssh", "hostname", "ssh", "os_name", "ssh", "os_version", "ssh",
                "vcpu", "ssh", "mem_gb", "ssh"), withSsh.fieldSources());

        HostMerger.Merged withAgent = HostMerger.merge(asHost(withSsh), HostSource.AGENT,
                candidate("10.0.0.20", "db-01", null, null, 8, 16));
        assertEquals("db-01", withAgent.hostname());
        assertEquals("centos", withAgent.osName(), "Agent 未提供的字段保留无代理来源值");
        assertEquals("7.9", withAgent.osVersion());
        assertEquals(8, withAgent.vcpu(), "Agent 优先级高于无代理");
        assertEquals(16, withAgent.memGb());
        assertEquals(List.of(HostSource.AGENT, HostSource.SSH, HostSource.IMPORT), withAgent.sources());
        assertEquals(Map.of("ip", "agent", "hostname", "agent", "os_name", "ssh", "os_version", "ssh",
                "vcpu", "agent", "mem_gb", "agent"), withAgent.fieldSources());
    }

    @Test
    void lowerPrioritySourceDoesNotOverrideHigherPriorityFields() {
        Host agent = asHost(HostMerger.merge(null, HostSource.AGENT,
                candidate("10.0.0.5", "db-01", "ubuntu", "22.04", 8, 16)));

        HostMerger.Merged merged = HostMerger.merge(agent, HostSource.IMPORT,
                candidate("10.0.0.5", "import-host", "import-os", "9.9", 2, 2));

        assertEquals("db-01", merged.hostname(), "低优先级来源不得覆盖高优先级字段值");
        assertEquals("ubuntu", merged.osName());
        assertEquals("22.04", merged.osVersion());
        assertEquals(8, merged.vcpu());
        assertEquals(16, merged.memGb());
        assertEquals(List.of(HostSource.AGENT, HostSource.IMPORT), merged.sources());
        assertEquals("agent", merged.fieldSources().get("hostname"));
        assertEquals("agent", merged.fieldSources().get("os_name"));
        assertEquals("agent", merged.fieldSources().get("vcpu"));
        assertEquals("agent", merged.fieldSources().get("mem_gb"));
    }

    @Test
    void cloudApiOutranksImportAndBelowNoAgent() {
        Host imported = asHost(HostMerger.merge(null, HostSource.IMPORT,
                candidate("10.0.0.6", "app-01", "import-os", "1.0", 1, 1)));
        Host withCloud = asHost(HostMerger.merge(imported, HostSource.CLOUD_API,
                candidate("10.0.0.6", "app-01", null, null, 4, 8)));
        assertEquals("import-os", withCloud.osName(), "云 API 未提供的字段保留导入清单值");
        assertEquals(4, withCloud.vcpu(), "云 API 优先级高于导入清单");
        assertEquals(List.of(HostSource.CLOUD_API, HostSource.IMPORT), withCloud.sources());

        HostMerger.Merged withSsh = HostMerger.merge(withCloud, HostSource.SSH,
                candidate("10.0.0.6", "app-01", "centos", "8", 4, 8));
        assertEquals("centos", withSsh.osName(), "无代理优先级高于云 API");
        assertEquals(List.of(HostSource.SSH, HostSource.CLOUD_API, HostSource.IMPORT), withSsh.sources());
        assertEquals("ssh", withSsh.fieldSources().get("os_name"));
        assertEquals("ssh", withSsh.fieldSources().get("vcpu"), "更高优先级来源提供该字段后来源更新为 ssh");
    }

    @Test
    void sameSourceRefreshesValues() {
        Host ssh = asHost(HostMerger.merge(null, HostSource.SSH,
                candidate("10.0.0.5", "db-01", "centos", "7.9", 4, 8)));

        HostMerger.Merged refreshed = HostMerger.merge(ssh, HostSource.SSH,
                candidate("10.0.0.5", "db-01", "centos", "7.9", 16, 32));

        assertEquals(16, refreshed.vcpu());
        assertEquals(32, refreshed.memGb());
        assertEquals(List.of(HostSource.SSH), refreshed.sources());
        assertEquals("ssh", refreshed.fieldSources().get("vcpu"));
    }

    @Test
    void lowerPrioritySourceFillsMissingField() {
        Host ssh = asHost(HostMerger.merge(null, HostSource.SSH,
                candidate("10.0.0.5", "db-01", null, null, 4, null)));

        HostMerger.Merged merged = HostMerger.merge(ssh, HostSource.IMPORT,
                candidate("10.0.0.5", "import-host", "import-os", "1.0", 2, 8));

        assertEquals("db-01", merged.hostname());
        assertEquals("import-os", merged.osName(), "空字段可由任意来源补齐");
        assertEquals("1.0", merged.osVersion());
        assertEquals(4, merged.vcpu(), "已有高优先级值不被覆盖");
        assertEquals(8, merged.memGb(), "空字段可由低优先级来源补齐");
        assertEquals("ssh", merged.fieldSources().get("hostname"));
        assertEquals("import", merged.fieldSources().get("os_name"));
        assertEquals("import", merged.fieldSources().get("os_version"));
        assertEquals("ssh", merged.fieldSources().get("vcpu"));
        assertEquals("import", merged.fieldSources().get("mem_gb"));
    }

    @Test
    void missingIncomingValuesDoNotClearExistingFields() {
        Host ssh = asHost(HostMerger.merge(null, HostSource.SSH,
                candidate("10.0.0.5", "db-01", "centos", "7.9", 4, 8)));

        HostMerger.Merged merged = HostMerger.merge(ssh, HostSource.AGENT,
                candidate(null, null, null, null, null, null));

        assertEquals("10.0.0.5", merged.ip());
        assertEquals("db-01", merged.hostname());
        assertEquals("centos", merged.osName());
        assertEquals("7.9", merged.osVersion());
        assertEquals(4, merged.vcpu());
        assertEquals(8, merged.memGb());
        assertEquals("ssh", merged.fieldSources().get("ip"));
        assertEquals("ssh", merged.fieldSources().get("os_name"));
        assertEquals(List.of(HostSource.AGENT, HostSource.SSH), merged.sources());
    }

    @Test
    void equalPriorityDifferentSourceKeepsFirstValue() {
        Host ssh = asHost(HostMerger.merge(null, HostSource.SSH,
                candidate("10.0.0.5", "db-01", "centos", "7.9", 4, 8)));

        HostMerger.Merged merged = HostMerger.merge(ssh, HostSource.WINRM,
                candidate("10.0.0.5", "db-01", "windows", "2019", 4, 8));

        assertEquals("centos", merged.osName(), "同优先级不同来源保持已有取值");
        assertEquals("ssh", merged.fieldSources().get("os_name"));
        assertEquals(List.of(HostSource.SSH, HostSource.WINRM), merged.sources());
    }

    @Test
    void ipIsFilledWhenExistingHostHadNoIp() {
        Host imported = asHost(HostMerger.merge(null, HostSource.IMPORT,
                candidate(null, "web-01", null, null, null, null)));
        assertNull(imported.ip());
        assertEquals("import", imported.fieldSources().get("hostname"));

        HostMerger.Merged merged = HostMerger.merge(imported, HostSource.SSH,
                candidate("10.0.0.30", "web-01", "ubuntu", "22.04", 2, 4));

        assertEquals("10.0.0.30", merged.ip());
        assertEquals("ssh", merged.fieldSources().get("ip"));
        assertEquals("ubuntu", merged.osName());
        assertEquals(List.of(HostSource.SSH, HostSource.IMPORT), merged.sources());
    }

    @Test
    void publicIpsOnlyRefreshedByCloudApiSnapshot() {
        HostMerger.Merged cloud = HostMerger.merge(null, HostSource.CLOUD_API,
                new HostMerger.Candidate("10.0.0.5", new HostFields("ecs", "centos", "7.9", 4, 8),
                        List.of("47.1.2.3")));
        assertEquals(List.of("47.1.2.3"), cloud.publicIps());

        HostMerger.Merged withSsh = HostMerger.merge(asHost(cloud), HostSource.SSH,
                candidate("47.1.2.3", "ecs", "centos", "7.9", 4, 8));
        assertEquals(List.of("47.1.2.3"), withSsh.publicIps(), "非云来源不修改公网地址");

        HostMerger.Merged missingKey = HostMerger.merge(asHost(withSsh), HostSource.CLOUD_API,
                candidate("10.0.0.5", "ecs", null, null, null, null));
        assertEquals(List.of("47.1.2.3"), missingKey.publicIps(), "旧节点未上报键保持原值");

        HostMerger.Merged rebound = HostMerger.merge(asHost(missingKey), HostSource.CLOUD_API,
                new HostMerger.Candidate("10.0.0.5", HostFields.empty(null), List.of("47.9.9.9")));
        assertEquals(List.of("47.9.9.9"), rebound.publicIps(), "云快照整体替换");

        HostMerger.Merged unbound = HostMerger.merge(asHost(rebound), HostSource.CLOUD_API,
                new HostMerger.Candidate("10.0.0.5", HostFields.empty(null), List.of()));
        assertEquals(List.of(), unbound.publicIps(), "空数组表示解绑清空");
    }

    @Test
    void publicIpMatchKeepsPrivateIpIdentity() {
        Host cloud = asHost(HostMerger.merge(null, HostSource.CLOUD_API,
                new HostMerger.Candidate("10.0.0.5", new HostFields("ecs", "centos", "7.9", 4, 8),
                        List.of("47.1.2.3"))));

        HostMerger.Merged merged = HostMerger.merge(cloud, HostSource.SSH,
                new HostMerger.Candidate(null, new HostFields("ecs", "centos", "7.9", 4, 8), null));

        assertEquals("10.0.0.5", merged.ip(), "公网 IP 命中不改变私网 IP 身份");
        assertEquals("cloud_api", merged.fieldSources().get("ip"));
        assertEquals(List.of("47.1.2.3"), merged.publicIps());
        assertEquals(List.of(HostSource.SSH, HostSource.CLOUD_API), merged.sources());
    }

    @Test
    void sourceEnumParsesCodesAndOrdersPriority() {
        assertEquals(HostSource.AGENT, HostSource.parse(" AGENT ").orElseThrow());
        assertEquals(HostSource.SSH, HostSource.parse("ssh").orElseThrow());
        assertEquals(HostSource.WINRM, HostSource.parse("WinRM").orElseThrow());
        assertEquals(HostSource.CLOUD_API, HostSource.parse("cloud_api").orElseThrow());
        assertEquals(HostSource.IMPORT, HostSource.parse("import").orElseThrow());
        assertTrue(HostSource.parse(null).isEmpty());
        assertTrue(HostSource.parse(" ").isEmpty());
        assertTrue(HostSource.parse("bogus").isEmpty());
        assertTrue(HostSource.AGENT.priority() < HostSource.SSH.priority());
        assertEquals(HostSource.SSH.priority(), HostSource.WINRM.priority());
        assertTrue(HostSource.WINRM.priority() < HostSource.CLOUD_API.priority());
        assertTrue(HostSource.CLOUD_API.priority() < HostSource.IMPORT.priority());
        assertTrue(HostSource.SSH.noAgent());
        assertTrue(HostSource.WINRM.noAgent());
        assertEquals(false, HostSource.AGENT.noAgent());
        assertThrows(IllegalArgumentException.class,
                () -> HostMerger.merge(null, null, candidate(null, null, null, null, null, null)));
    }
}
