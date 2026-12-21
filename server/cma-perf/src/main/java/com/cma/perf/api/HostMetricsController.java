package com.cma.perf.api;

import com.cma.common.ApiResponse;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.perf.app.HostMetricsQueryService;
import com.cma.perf.domain.HostMetrics;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * 主机性能曲线接口（T3-16，P-02 ~ P-04）：
 * 返回时间序列点、avg/p95/peak 统计值与 T3-14 缺失时段；VIEW 权限，客户角色未定版 40303，归档只读可查。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/hosts/{hostId}/metrics")
public class HostMetricsController {

    private final HostMetricsQueryService metrics;

    public HostMetricsController(HostMetricsQueryService metrics) {
        this.metrics = metrics;
    }

    @GetMapping
    @RequirePerm(Permission.VIEW)
    public ApiResponse<HostMetricsDtos.HostMetricsResponse> getHostMetrics(
            @AuthenticationPrincipal TenantAware principal,
            @PathVariable UUID projectId,
            @PathVariable UUID hostId,
            @RequestParam(required = false) Integer days,
            @RequestParam(required = false) String metrics) {
        HostMetrics result = this.metrics.query(principal.tenantId(), projectId, hostId, days, metrics);
        return ApiResponse.ok(HostMetricsDtos.HostMetricsResponse.of(result));
    }
}
