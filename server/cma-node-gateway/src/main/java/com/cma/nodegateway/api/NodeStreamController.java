package com.cma.nodegateway.api;

import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

/**
 * 节点状态推送接口（T1-12）：SSE 长连接，订阅时下发一次快照，之后有变化即推送。
 * 项目标识走查询参数（EventSource 无法自定义请求头），权限与节点列表一致（WORKBENCH）。
 *
 * <p>映射上不声明 {@code produces}：响应内容类型由 {@link SseEmitter} 自己设为
 * {@code text/event-stream}，而声明 produces 会让业务错误（40301、40401 等）的 JSON 响应
 * 因内容协商失败而变成 406/500。客户端的 Accept 需同时包含 {@code application/json}。
 */
@RestController
@RequestMapping("/api/v1/stream")
public class NodeStreamController {

    private final NodeStatusStream stream;

    public NodeStreamController(NodeStatusStream stream) {
        this.stream = stream;
    }

    @GetMapping("/nodes")
    @RequirePerm(Permission.WORKBENCH)
    public SseEmitter nodes(@AuthenticationPrincipal TenantAware principal, @RequestParam UUID projectId) {
        return stream.subscribe(principal.tenantId(), projectId);
    }
}
