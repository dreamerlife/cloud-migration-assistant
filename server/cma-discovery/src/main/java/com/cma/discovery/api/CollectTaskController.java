package com.cma.discovery.api;

import com.cma.common.ApiResponse;
import com.cma.common.PageQuery;
import com.cma.common.PageResult;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.discovery.app.CollectTaskService;
import com.cma.discovery.domain.CollectTask;
import com.cma.discovery.domain.CollectTaskJumpHost;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 采集任务接口（T2-07，D-01、D-08）：列表、创建、详情与失败明细、重试失败主机、取消与删除已结束任务。
 * 查看类权限 WORKBENCH，写操作权限 TASK（仅交付工程师）；归档项目写操作由归档守卫返回 40302。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/collect-tasks")
public class CollectTaskController {

    private final CollectTaskService tasks;

    public CollectTaskController(CollectTaskService tasks) {
        this.tasks = tasks;
    }

    @GetMapping
    @RequirePerm(Permission.WORKBENCH)
    public ApiResponse<PageResult<CollectTaskDtos.TaskResponse>> list(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId, @Valid PageQuery page) {
        PageResult<CollectTask> result = tasks.list(principal.tenantId(), projectId, page);
        return ApiResponse.ok(new PageResult<>(result.items().stream()
                .map(CollectTaskDtos.TaskResponse::of).toList(), result.total(), result.page(), result.size()));
    }

    @PostMapping
    @RequirePerm(Permission.TASK)
    public ApiResponse<CollectTaskDtos.TaskResponse> create(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId,
            @Valid @RequestBody CollectTaskDtos.CreateRequest request) {
        CollectTask created = tasks.create(principal.tenantId(), projectId, principal.userId(),
                new CollectTaskService.CreateCommand(request.name(), request.nodeId(), request.method(),
                        request.targets(), request.credentialAlias(), toJumpHosts(request.jumpHosts()),
                        request.items(), request.perfDays(), request.concurrency(), request.samplingEnabled()));
        return ApiResponse.ok(CollectTaskDtos.TaskResponse.of(created));
    }

    @GetMapping("/{taskId}")
    @RequirePerm(Permission.WORKBENCH)
    public ApiResponse<CollectTaskDtos.TaskResponse> detail(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId,
            @PathVariable UUID taskId) {
        return ApiResponse.ok(CollectTaskDtos.TaskResponse.of(tasks.get(principal.tenantId(), projectId, taskId)));
    }

    @PostMapping("/{taskId}/retry")
    @RequirePerm(Permission.TASK)
    public ApiResponse<CollectTaskDtos.TaskResponse> retry(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId,
            @PathVariable UUID taskId, @Valid @RequestBody(required = false) CollectTaskDtos.RetryRequest request) {
        var command = request == null ? null
                : new CollectTaskService.RetryCommand(request.targets(), request.credentialAlias());
        return ApiResponse.ok(CollectTaskDtos.TaskResponse.of(
                tasks.retry(principal.tenantId(), projectId, principal.userId(), taskId, command)));
    }

    @PostMapping("/{taskId}/cancel")
    @RequirePerm(Permission.TASK)
    public ApiResponse<CollectTaskDtos.TaskResponse> cancel(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId,
            @PathVariable UUID taskId) {
        return ApiResponse.ok(CollectTaskDtos.TaskResponse.of(
                tasks.cancel(principal.tenantId(), projectId, principal.userId(), taskId)));
    }

    @DeleteMapping("/{taskId}")
    @RequirePerm(Permission.TASK)
    public ApiResponse<Void> delete(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId,
            @PathVariable UUID taskId) {
        tasks.delete(principal.tenantId(), projectId, principal.userId(), taskId);
        return ApiResponse.ok(null);
    }

    private static List<CollectTaskJumpHost> toJumpHosts(List<CollectTaskDtos.JumpHostRequest> jumpHosts) {
        if (jumpHosts == null) {
            return List.of();
        }
        return jumpHosts.stream()
                .map(jump -> new CollectTaskJumpHost(jump.address(), jump.credentialAlias()))
                .toList();
    }
}
