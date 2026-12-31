package com.cma.discovery.api;

import com.cma.common.ApiResponse;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.discovery.app.CloudSyncService;
import com.cma.discovery.domain.CollectTask;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 云 API 同步触发与查询接口（T3-04~T3-07，D-02、ADR-13）。
 * 触发权限 TASK（归档项目 40302），查询权限 VIEW。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}")
public class CloudSyncController {

    private final CloudSyncService cloudSync;

    public CloudSyncController(CloudSyncService cloudSync) {
        this.cloudSync = cloudSync;
    }

    @PostMapping("/cloud-sync")
    @RequirePerm(Permission.TASK)
    public ApiResponse<CollectTaskDtos.TaskResponse> triggerSync(
            @AuthenticationPrincipal TenantAware principal,
            @PathVariable UUID projectId,
            @Valid @RequestBody CloudSyncDtos.TriggerRequest request) {
        CollectTask task = cloudSync.triggerSync(principal.tenantId(), projectId, principal.userId(),
                new CloudSyncService.TriggerCommand(request.nodeId(), request.provider(),
                        request.regions(), request.credentialAlias(), request.perfDays(), request.sourceTaskId()));
        return ApiResponse.ok(CollectTaskDtos.TaskResponse.of(task));
    }

    @GetMapping("/cloud-resources")
    @RequirePerm(Permission.VIEW)
    public ApiResponse<List<CloudSyncDtos.CloudResourceResponse>> listResources(
            @AuthenticationPrincipal TenantAware principal,
            @PathVariable UUID projectId,
            @RequestParam(required = false) String provider,
            @RequestParam(required = false) String resourceKind) {
        return ApiResponse.ok(cloudSync.listResources(principal.tenantId(), projectId, provider, resourceKind)
                .stream().map(CloudSyncDtos.CloudResourceResponse::of).toList());
    }

    @GetMapping("/cloud-supplements")
    @RequirePerm(Permission.VIEW)
    public ApiResponse<List<CloudSyncDtos.CloudSupplementResponse>> listSupplements(
            @AuthenticationPrincipal TenantAware principal,
            @PathVariable UUID projectId,
            @RequestParam(required = false) String provider) {
        return ApiResponse.ok(cloudSync.listSupplements(principal.tenantId(), projectId, provider)
                .stream().map(CloudSyncDtos.CloudSupplementResponse::of).toList());
    }
}
