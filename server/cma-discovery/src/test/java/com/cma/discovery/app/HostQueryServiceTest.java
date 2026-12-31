package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.common.ProjectRoleContext;
import com.cma.common.Role;
import com.cma.discovery.domain.CloudResource;
import com.cma.discovery.domain.CloudResourceRepository;
import com.cma.discovery.domain.HostDetail;
import com.cma.discovery.domain.HostDetectionRepository;
import com.cma.discovery.domain.HostFilter;
import com.cma.discovery.domain.HostFilterOptions;
import com.cma.discovery.domain.HostPowerStatus;
import com.cma.discovery.domain.HostQueryRepository;
import com.cma.discovery.domain.HostSource;
import com.cma.discovery.domain.HostSummary;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T2-11 资源清单查询服务：筛选参数解析、分页、详情进程/端口装配、客户定版范围与不存在主机 */
@ExtendWith(MockitoExtension.class)
class HostQueryServiceTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final UUID APP = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-18T00:00:00Z");

    @Mock
    private HostQueryRepository repository;
    @Mock
    private HostDetectionRepository detections;
    @Mock
    private CloudResourceRepository cloudResources;

    private HostQueryService service;

    @BeforeEach
    void setUp() {
        service = new HostQueryService(repository, detections, cloudResources, new ObjectMapper());
    }

    @AfterEach
    void clearRole() {
        ProjectRoleContext.clear();
    }

    private HostSummary summary() {
        return new HostSummary(HOST, PROJECT, "10.0.0.5", "db-01", "centos", "7.9", 4, 8, APP, "核心系统",
                List.of("ssh", "agent"), List.of("闲置"), List.of("database"), Map.of("os_name", "ssh"), NOW);
    }

    @Test
    void listsWithParsedFiltersAndPagination() {
        when(repository.findPage(eq(TENANT), eq(PROJECT), any(HostFilter.class), eq(20L), eq(20)))
                .thenReturn(List.of(summary()));
        when(repository.count(eq(TENANT), eq(PROJECT), any(HostFilter.class))).thenReturn(21L);

        PageResult<HostSummary> result = service.list(TENANT, PROJECT, PageQuery.of(2, 20, null),
                "  db-01  ", " SSH ", APP, " 闲置 ", " Running ", " stopped ");

        assertEquals(21L, result.total());
        assertEquals(1, result.items().size());
        ArgumentCaptor<HostFilter> filter = ArgumentCaptor.forClass(HostFilter.class);
        verify(repository).findPage(eq(TENANT), eq(PROJECT), filter.capture(), eq(20L), eq(20));
        assertEquals("db-01", filter.getValue().keyword());
        assertEquals(HostSource.SSH, filter.getValue().source());
        assertEquals(APP, filter.getValue().appId());
        assertEquals("闲置", filter.getValue().tag());
        assertEquals(HostPowerStatus.RUNNING, filter.getValue().powerStatus());
        assertEquals("stopped", filter.getValue().agentStatus());
    }

    @Test
    void blankFiltersBecomeNullAndInvalidSourceIsBadRequest() {
        when(repository.findPage(eq(TENANT), eq(PROJECT), any(HostFilter.class), eq(0L), eq(20)))
                .thenReturn(List.of());
        when(repository.count(eq(TENANT), eq(PROJECT), any(HostFilter.class))).thenReturn(0L);

        service.list(TENANT, PROJECT, PageQuery.of(1, 20, null), " ", " ", null, " ", " ", " ");

        ArgumentCaptor<HostFilter> filter = ArgumentCaptor.forClass(HostFilter.class);
        verify(repository).findPage(eq(TENANT), eq(PROJECT), filter.capture(), eq(0L), eq(20));
        assertNull(filter.getValue().keyword());
        assertNull(filter.getValue().source());
        assertNull(filter.getValue().tag());
        assertNull(filter.getValue().powerStatus());
        assertNull(filter.getValue().agentStatus());
        PageQuery page = PageQuery.of(1, 20, null);
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.list(TENANT, PROJECT, page, null, null, null, null, "active", null)).errorCode());
        assertEquals(ErrorCode.BAD_REQUEST, assertThrows(BizException.class,
                () -> service.list(TENANT, PROJECT, page, null, null, null, null, null, "running")).errorCode());

        BizException invalid = assertThrows(BizException.class,
                () -> service.list(TENANT, PROJECT, PageQuery.of(1, 20, null), null, "bogus", null, null, null, null));
        assertEquals(ErrorCode.BAD_REQUEST, invalid.errorCode());
    }

    @Test
    void detailAssemblesProcessesAndPortsFromPrioritySnapshot() {
        HostDetail.MiddlewareEntry mysql = new HostDetail.MiddlewareEntry("mysql", "8.0.36", "pid:300",
                Map.of("processName", "mysqld", "ports", List.of(3306)));
        when(repository.findDetail(TENANT, PROJECT, HOST))
                .thenReturn(Optional.of(new HostDetail(summary(), List.of(mysql), List.of(), List.of(), List.of(), List.of())));
        String payload = "{\"software\":{\"processes\":[{\"pid\":300,\"user\":\"mysql\",\"comm\":\"mysqld\","
                + "\"args\":\"/usr/sbin/mysqld\"}]},\"network\":{\"listening_ports\":[{\"protocol\":\"tcp\","
                + "\"address\":\"0.0.0.0\",\"port\":3306,\"process\":\"mysqld\",\"pid\":300}]},"
                + "\"resources\":{\"disks\":[{\"name\":\"sda\",\"type\":\"disk\",\"model\":\"Virtual Disk\","
                + "\"size_bytes\":42949672960,\"rotational\":true,\"mountpoint\":null}],"
                + "\"partitions\":[{\"device\":\"/dev/sda2\",\"mountpoint\":\"/\",\"fstype\":\"xfs\","
                + "\"size_bytes\":41875931136,\"used_bytes\":10485760000,\"available_bytes\":31390171136}]}}";
        when(detections.findPayloadsByPriority(TENANT, PROJECT, HOST))
                .thenReturn(List.of("{\"system\":{\"hostname\":\"db-01\"}}", payload));

        HostDetail detail = service.detail(TENANT, PROJECT, HOST);

        assertEquals("db-01", detail.host().hostname());
        assertEquals(1, detail.middleware().size());
        assertEquals("mysql", detail.middleware().get(0).type());
        assertEquals(1, detail.processes().size());
        assertEquals(300, detail.processes().get(0).pid());
        assertEquals("mysql", detail.processes().get(0).user());
        assertEquals("mysqld", detail.processes().get(0).comm());
        assertEquals(1, detail.ports().size());
        assertEquals(3306, detail.ports().get(0).port());
        assertEquals("tcp", detail.ports().get(0).protocol());
        assertEquals(1, detail.disks().size());
        assertEquals("sda", detail.disks().get(0).name());
        assertEquals(42949672960L, detail.disks().get(0).sizeBytes());
        assertEquals(Boolean.TRUE, detail.disks().get(0).rotational());
        assertEquals(1, detail.partitions().size());
        assertEquals("/dev/sda2", detail.partitions().get(0).device());
        assertEquals("/", detail.partitions().get(0).mountpoint());
        assertEquals("xfs", detail.partitions().get(0).fstype());
        assertEquals(41875931136L, detail.partitions().get(0).sizeBytes());
        assertEquals(10485760000L, detail.partitions().get(0).usedBytes());
        assertEquals(31390171136L, detail.partitions().get(0).availableBytes());
    }

    @Test
    void detailReturnsEmptyInventoryWhenNoSnapshotDataAndNotFoundForUnknownHost() {
        when(repository.findDetail(TENANT, PROJECT, HOST))
                .thenReturn(Optional.of(new HostDetail(summary(), List.of(), List.of(), List.of(), List.of(), List.of())));
        when(detections.findPayloadsByPriority(TENANT, PROJECT, HOST)).thenReturn(List.of("{}"));

        HostDetail detail = service.detail(TENANT, PROJECT, HOST);
        assertTrue(detail.processes().isEmpty());
        assertTrue(detail.ports().isEmpty());
        assertTrue(detail.disks().isEmpty());
        assertTrue(detail.partitions().isEmpty());

        UUID missing = UUID.randomUUID();
        when(repository.findDetail(TENANT, PROJECT, missing)).thenReturn(Optional.empty());
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BizException.class,
                () -> service.detail(TENANT, PROJECT, missing)).errorCode());
    }

    @Test
    void detailFallsBackToCloudDisksWhenSnapshotHasNoOsDisks() {
        when(repository.findDetail(TENANT, PROJECT, HOST))
                .thenReturn(Optional.of(new HostDetail(summary(), List.of(), List.of(), List.of(), List.of(),
                        List.of())));
        String cloudPayload = "{\"system\":{\"hostname\":\"ecs-01\"},\"resources\":{\"vcpu\":4,\"mem_bytes\":8589934592},"
                + "\"cloud\":{\"provider\":\"ctyun\",\"region\":\"200000002401\",\"instance_id\":\"inst-1\"}}";
        when(detections.findPayloadsByPriority(TENANT, PROJECT, HOST)).thenReturn(List.of(cloudPayload));
        when(cloudResources.findResources(TENANT, PROJECT, "ctyun", "disk")).thenReturn(List.of(
                new CloudResource(UUID.randomUUID(), TENANT, PROJECT, "ctyun", "200000002401", "disk", "disk-a",
                        "系统盘", "{\"id\":\"disk-a\",\"name\":\"sys-disk\",\"type\":\"SSD\","
                        + "\"instance_id\":\"inst-1\",\"size_gb\":100}", NOW),
                new CloudResource(UUID.randomUUID(), TENANT, PROJECT, "ctyun", "200000002401", "disk", "disk-b",
                        "其他实例盘", "{\"id\":\"disk-b\",\"name\":\"other-disk\",\"type\":\"SSD\","
                        + "\"instance_id\":\"inst-2\",\"size_gb\":200}", NOW),
                new CloudResource(UUID.randomUUID(), TENANT, PROJECT, "ctyun", "other-region", "disk", "disk-c",
                        "其他地域盘", "{\"id\":\"disk-c\",\"name\":\"region-disk\",\"type\":\"SSD\","
                        + "\"instance_id\":\"inst-1\",\"size_gb\":50}", NOW)));

        HostDetail detail = service.detail(TENANT, PROJECT, HOST);

        assertEquals(1, detail.disks().size());
        HostDetail.DiskEntry disk = detail.disks().get(0);
        assertEquals("sys-disk", disk.name());
        assertEquals("SSD", disk.type());
        assertEquals("disk-a", disk.model());
        assertEquals(100L * 1024L * 1024L * 1024L, disk.sizeBytes());
        assertNull(disk.rotational());
        assertNull(disk.mountpoint());
        assertTrue(detail.partitions().isEmpty());
    }

    @Test
    void detailKeepsOsDisksWithoutQueryingCloudResourcesWhenPresent() {
        when(repository.findDetail(TENANT, PROJECT, HOST))
                .thenReturn(Optional.of(new HostDetail(summary(), List.of(), List.of(), List.of(), List.of(),
                        List.of())));
        String sshPayload = "{\"resources\":{\"disks\":[{\"name\":\"sda\",\"type\":\"disk\","
                + "\"model\":\"Virtual Disk\",\"size_bytes\":42949672960,\"rotational\":true,\"mountpoint\":null}]}}";
        String cloudPayload = "{\"cloud\":{\"provider\":\"ctyun\",\"region\":\"200000002401\","
                + "\"instance_id\":\"inst-1\"}}";
        when(detections.findPayloadsByPriority(TENANT, PROJECT, HOST))
                .thenReturn(List.of(sshPayload, cloudPayload));

        HostDetail detail = service.detail(TENANT, PROJECT, HOST);

        assertEquals(1, detail.disks().size());
        assertEquals("sda", detail.disks().get(0).name());
        verify(cloudResources, org.mockito.Mockito.never()).findResources(any(), any(), any(), any());
    }

    @Test
    void filtersDelegatesAndCustomerRequiresFrozenVersion() {
        HostFilterOptions options = new HostFilterOptions(
                List.of(new HostFilterOptions.Application(APP, "核心系统")), List.of("ssh"), List.of("闲置"));
        when(repository.findFilterOptions(TENANT, PROJECT)).thenReturn(options);
        assertEquals(options, service.filters(TENANT, PROJECT));

        ProjectRoleContext.set(PROJECT, List.of(Role.CUSTOMER));
        assertEquals(ErrorCode.CUSTOMER_FROZEN_ONLY, assertThrows(BizException.class,
                () -> service.list(TENANT, PROJECT, PageQuery.of(1, 20, null), null, null, null, null, null, null)).errorCode());
        assertEquals(ErrorCode.CUSTOMER_FROZEN_ONLY, assertThrows(BizException.class,
                () -> service.detail(TENANT, PROJECT, HOST)).errorCode());
        assertEquals(ErrorCode.CUSTOMER_FROZEN_ONLY, assertThrows(BizException.class,
                () -> service.filters(TENANT, PROJECT)).errorCode());
    }
}
