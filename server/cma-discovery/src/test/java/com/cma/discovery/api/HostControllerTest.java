package com.cma.discovery.api;

import com.cma.common.ApiResponse;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.common.TenantAware;
import com.cma.discovery.app.HostQueryService;
import com.cma.discovery.domain.HostDetail;
import com.cma.discovery.domain.HostFilterOptions;
import com.cma.discovery.domain.HostSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

/** T2-11 资源清单控制器：列表、详情与筛选项映射 */
@ExtendWith(MockitoExtension.class)
class HostControllerTest {

    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID USER = UUID.randomUUID();
    private static final UUID PROJECT = UUID.randomUUID();
    private static final UUID HOST = UUID.randomUUID();
    private static final UUID APP = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-18T00:00:00Z");

    @Mock
    private HostQueryService service;

    private HostController controller;
    private final TenantAware principal = new TenantAware() {
        @Override
        public UUID tenantId() {
            return TENANT;
        }

        @Override
        public UUID userId() {
            return USER;
        }
    };

    @BeforeEach
    void setUp() {
        controller = new HostController(service);
    }

    private HostSummary summary() {
        return new HostSummary(HOST, PROJECT, "10.0.0.5", "db-01", "centos", "7.9", 4, 8, APP, "核心系统",
                List.of("ssh", "agent"), List.of("闲置"), List.of("database"), Map.of("os_name", "ssh"), NOW);
    }

    @Test
    void mapsListResponse() {
        PageQuery page = PageQuery.of(1, 20, null);
        when(service.list(TENANT, PROJECT, page, "db", "ssh", APP, "闲置"))
                .thenReturn(PageResult.of(List.of(summary()), 1, page));

        ApiResponse<PageResult<HostDtos.SummaryResponse>> response =
                controller.list(principal, PROJECT, page, "db", "ssh", APP, "闲置");

        assertEquals(1, response.data().total());
        HostDtos.SummaryResponse item = response.data().items().get(0);
        assertEquals(HOST, item.id());
        assertEquals("db-01", item.hostname());
        assertEquals("核心系统", item.appName());
        assertEquals(List.of("ssh", "agent"), item.sources());
        assertEquals("ssh", item.fieldSources().get("os_name"));
    }

    @Test
    void mapsDetailResponseWithMiddlewareProcessesAndPorts() {
        HostDetail detail = new HostDetail(summary(),
                List.of(new HostDetail.MiddlewareEntry("mysql", "8.0.36", "pid:300",
                        Map.of("processName", "mysqld"))),
                List.of(new HostDetail.ProcessEntry(300, "mysql", "mysqld", "/usr/sbin/mysqld")),
                List.of(new HostDetail.PortEntry("tcp", "0.0.0.0", 3306, "mysqld", 300)));
        when(service.detail(TENANT, PROJECT, HOST)).thenReturn(detail);

        HostDtos.DetailResponse response = controller.detail(principal, PROJECT, HOST).data();

        assertEquals("db-01", response.host().hostname());
        assertEquals(1, response.middleware().size());
        assertEquals("mysql", response.middleware().get(0).type());
        assertEquals("mysqld", response.processes().get(0).comm());
        assertEquals(3306, response.ports().get(0).port());
    }

    @Test
    void mapsFilterOptions() {
        when(service.filters(TENANT, PROJECT)).thenReturn(new HostFilterOptions(
                List.of(new HostFilterOptions.Application(APP, "核心系统")), List.of("ssh"), List.of("闲置")));

        HostDtos.FiltersResponse response = controller.filters(principal, PROJECT).data();

        assertEquals(1, response.applications().size());
        assertEquals(APP, response.applications().get(0).id());
        assertEquals(List.of("ssh"), response.sources());
        assertEquals(List.of("闲置"), response.tags());
    }
}
