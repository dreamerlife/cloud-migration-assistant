package com.cma.discovery.api;

import com.cma.common.ApiResponse;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.discovery.app.CollectTaskService;
import com.cma.discovery.app.SamplingService;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.PerfSampling;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 逐主机无代理采样接口（A-04）：任务下主机采样状态分页与仅停止该任务采样。
 * 读取权限 WORKBENCH，停止权限 TASK；归档项目写接口由归档守卫返回 40302。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/collect-tasks")
public class SamplingController {

    private final SamplingService sampling;
    private final CollectTaskService tasks;

    public SamplingController(SamplingService sampling, CollectTaskService tasks) {
        this.sampling = sampling;
        this.tasks = tasks;
    }

    @GetMapping("/{taskId}/sampling")
    @RequirePerm(Permission.WORKBENCH)
    public ApiResponse<SamplingDtos.DetailResponse> jobs(@AuthenticationPrincipal TenantAware principal,
                                                         @PathVariable UUID projectId, @PathVariable UUID taskId,
                                                         @Valid PageQuery page) {
        tasks.get(principal.tenantId(), projectId, taskId);
        List<PerfSampling> jobs = sampling.listJobs(principal.tenantId(), projectId, taskId, page.offset(), page.size());
        long total = sampling.countJobs(principal.tenantId(), projectId, taskId);
        PageResult<SamplingDtos.JobResponse> result = new PageResult<>(
                jobs.stream().map(SamplingDtos.JobResponse::of).toList(), total, page.page(), page.size());
        List<SamplingDtos.SkipResponse> skips = sampling.skips(principal.tenantId(), projectId, taskId).stream()
                .map(SamplingDtos.SkipResponse::of).toList();
        return ApiResponse.ok(new SamplingDtos.DetailResponse(result, skips));
    }

    @PostMapping("/{taskId}/stop-sampling")
    @RequirePerm(Permission.TASK)
    public ApiResponse<CollectTaskDtos.TaskResponse> stopSampling(@AuthenticationPrincipal TenantAware principal,
                                                                  @PathVariable UUID projectId,
                                                                  @PathVariable UUID taskId) {
        CollectTask task = sampling.stopSampling(principal.tenantId(), projectId, principal.userId(), taskId);
        return ApiResponse.ok(CollectTaskDtos.TaskResponse.of(task));
    }
}
