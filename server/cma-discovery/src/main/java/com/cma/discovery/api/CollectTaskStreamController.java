package com.cma.discovery.api;

import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

/**
 * 采集任务进度推送接口（T2-07）：SSE 长连接，订阅时下发一次任务列表快照，之后有变化即推送。
 * 项目标识走路径变量，权限与任务列表一致（WORKBENCH）。
 *
 * <p>映射上不声明 {@code produces}：响应内容类型由 {@link SseEmitter} 设为 {@code text/event-stream}，
 * 业务错误按 JSON 返回；客户端的 Accept 需同时包含 {@code application/json}。
 */
@RestController
@RequestMapping("/api/v1/stream/projects")
public class CollectTaskStreamController {

    private final CollectTaskStream stream;

    public CollectTaskStreamController(CollectTaskStream stream) {
        this.stream = stream;
    }

    @GetMapping("/{projectId}/collect-tasks")
    @RequirePerm(Permission.WORKBENCH)
    public SseEmitter tasks(@AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId) {
        return stream.subscribe(principal.tenantId(), projectId);
    }
}
