package com.cma.nodegateway.api;

import com.cma.common.ApiResponse;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.nodegateway.app.NodeManagementService;
import com.cma.nodegateway.app.NodeRegistrationService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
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
 * 节点管理接口（T1-08，架构 7.3）。节点按项目注册，权限按项目角色校验：
 * 生成注册令牌与注销节点用 TASK（仅交付工程师），查看节点列表用 WORKBENCH。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/nodes")
public class NodeController {

    private final NodeRegistrationService registration;
    private final NodeManagementService management;
    private final String publicGrpcAddress;

    public NodeController(NodeRegistrationService registration, NodeManagementService management,
                          @Value("${cma.node-gateway.public-grpc-address:}") String publicGrpcAddress) {
        this.registration = registration;
        this.management = management;
        this.publicGrpcAddress = publicGrpcAddress == null || publicGrpcAddress.isBlank()
                ? null : publicGrpcAddress.trim();
    }

    /**
     * 节点接入信息（T1-12）：控制台对外暴露的 gRPC 握手地址（host:port），
     * 前端据此生成可直接在客户服务器执行的注册命令；未配置时返回 null，由前端提示手工填写。
     */
    @GetMapping("/registration-info")
    @RequirePerm(Permission.WORKBENCH)
    public ApiResponse<NodeDtos.RegistrationInfoResponse> registrationInfo(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId) {
        return ApiResponse.ok(new NodeDtos.RegistrationInfoResponse(publicGrpcAddress));
    }

    /** 生成注册令牌：24 小时有效、单次使用，明文只返回一次 */
    @PostMapping("/registration-tokens")
    @RequirePerm(Permission.TASK)
    public ApiResponse<NodeDtos.RegistrationTokenResponse> createToken(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId,
            @Valid @RequestBody NodeDtos.RegistrationTokenRequest request) {
        return ApiResponse.ok(NodeDtos.RegistrationTokenResponse.of(
                registration.createToken(principal.tenantId(), projectId, request.mode(), principal.userId())));
    }

    /** 节点列表：模式、版本、在线状态（90 秒无消息即离线）、最后心跳 */
    @GetMapping
    @RequirePerm(Permission.WORKBENCH)
    public ApiResponse<List<NodeDtos.NodeResponse>> list(@AuthenticationPrincipal TenantAware principal,
                                                         @PathVariable UUID projectId) {
        return ApiResponse.ok(management.list(principal.tenantId(), projectId).stream()
                .map(NodeDtos.NodeResponse::of)
                .toList());
    }

    /** 注销节点并立即断开其长连接 */
    @DeleteMapping("/{nodeId}")
    @RequirePerm(Permission.TASK)
    public ApiResponse<Void> revoke(@AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId,
                                    @PathVariable UUID nodeId) {
        management.revoke(principal.tenantId(), projectId, nodeId);
        return ApiResponse.ok(null);
    }
}
