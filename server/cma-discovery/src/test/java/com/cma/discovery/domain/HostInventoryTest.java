package com.cma.discovery.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** T2-09 快照运行时清单解析：字段映射、去重、缺失/异常 payload 容错与 hasData 判定 */
class HostInventoryTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void parsesProcessesPortsPackagesServicesAndMountsWithDeduplication() {
        String payload = "{\"software\":{"
                + "\"processes\":[{\"pid\":101,\"comm\":\"nginx\",\"args\":\"nginx: master\"},"
                + "{\"pid\":101,\"comm\":\"nginx\",\"args\":\"nginx: master\"},{\"pid\":0,\"comm\":\"\"}],"
                + "\"packages\":[{\"name\":\"nginx\",\"version\":\"1.20.1\",\"source\":\"rpm\"},"
                + "{\"name\":\"NGINX\",\"version\":\"1.20.1\",\"source\":\"RPM\"}],"
                + "\"services\":[{\"name\":\"nginx.service\",\"description\":\"web\"},"
                + "{\"name\":\"NGINX.service\",\"description\":\"dup\"}]},"
                + "\"network\":{\"listening_ports\":[{\"protocol\":\"tcp\",\"address\":\"0.0.0.0\",\"port\":80,"
                + "\"process\":\"nginx\",\"pid\":101},{\"port\":0},{\"port\":70000}]},"
                + "\"storage\":{\"mounts\":[{\"source\":\"10.0.0.10:/data\",\"mountpoint\":\"/mnt/nfs\","
                + "\"fstype\":\"nfs4\"},{\"source\":\"10.0.0.10:/data\",\"mountpoint\":\"/mnt/nfs\","
                + "\"fstype\":\"NFS4\"}]}}";

        HostInventory inventory = HostInventory.parse(payload, mapper);

        assertEquals(1, inventory.processes().size());
        assertEquals(101, inventory.processes().get(0).pid());
        assertEquals(1, inventory.listeningPorts().size());
        assertEquals(80, inventory.listeningPorts().get(0).port());
        assertEquals(1, inventory.packages().size());
        assertEquals("nginx", inventory.packages().get(0).name());
        assertEquals(1, inventory.services().size());
        assertEquals(1, inventory.mounts().size());
        assertTrue(inventory.hasData());
    }

    @Test
    void parsesDisksAndPartitionsWithDeduplicationAndTolerantFields() {
        String payload = "{\"resources\":{"
                + "\"disks\":[{\"name\":\"sda\",\"type\":\"disk\",\"model\":\"Virtual Disk\","
                + "\"size_bytes\":42949672960,\"rotational\":true,\"mountpoint\":null},"
                + "{\"name\":\"SDA\",\"type\":\"DISK\",\"model\":\"virtual disk\","
                + "\"size_bytes\":42949672960,\"rotational\":true,\"mountpoint\":\"\"},"
                + "{\"type\":\"part\",\"size_bytes\":-1},"
                + "{\"name\":\"sdb\",\"size_bytes\":\"bad\",\"rotational\":\"yes\"}],"
                + "\"partitions\":[{\"device\":\"/dev/sda1\",\"mountpoint\":\"/boot\",\"fstype\":\"xfs\","
                + "\"size_bytes\":1073741824,\"used_bytes\":104857600,\"available_bytes\":968884224},"
                + "{\"device\":\"/dev/sda1\",\"mountpoint\":\"/boot\",\"fstype\":\"XFS\","
                + "\"size_bytes\":1073741824,\"used_bytes\":104857600,\"available_bytes\":968884224},"
                + "{\"size_bytes\":10}]}}";

        HostInventory inventory = HostInventory.parse(payload, mapper);

        assertEquals(2, inventory.disks().size());
        HostInventory.DiskInfo sda = inventory.disks().get(0);
        assertEquals("sda", sda.name());
        assertEquals("disk", sda.type());
        assertEquals("Virtual Disk", sda.model());
        assertEquals(42949672960L, sda.sizeBytes());
        assertEquals(Boolean.TRUE, sda.rotational());
        assertEquals(null, sda.mountpoint());
        HostInventory.DiskInfo sdb = inventory.disks().get(1);
        assertEquals(0L, sdb.sizeBytes());
        assertEquals(null, sdb.rotational());
        assertEquals(1, inventory.partitions().size());
        HostInventory.PartitionInfo boot = inventory.partitions().get(0);
        assertEquals("/dev/sda1", boot.device());
        assertEquals("/boot", boot.mountpoint());
        assertEquals("xfs", boot.fstype());
        assertEquals(1073741824L, boot.sizeBytes());
        assertEquals(104857600L, boot.usedBytes());
        assertEquals(968884224L, boot.availableBytes());
        assertTrue(inventory.hasData());
        assertTrue(HostInventory.parse("{\"resources\":{\"disks\":[{\"name\":\"sda\"}]}}", mapper).hasData(),
                "仅有磁盘信息也视为有效运行时清单");
    }

    @Test
    void toleratesBlankInvalidOrMinimalPayload() {
        assertFalse(HostInventory.parse(null, mapper).hasData());
        assertFalse(HostInventory.parse(" ", mapper).hasData());
        assertFalse(HostInventory.parse("not-json", mapper).hasData());
        assertFalse(HostInventory.parse("[]", mapper).hasData());
        assertFalse(HostInventory.parse("{\"system\":{\"hostname\":\"web-01\"}}", mapper).hasData(),
                "仅主机名等基础字段无运行时清单");
        assertFalse(HostInventory.parse("{\"software\":{\"processes\":\"oops\",\"packages\":[]}}", mapper)
                .hasData());
        assertTrue(HostInventory.parse("{\"software\":{\"packages\":[{\"name\":\"nginx\"}]}}", mapper).hasData());
    }
}
