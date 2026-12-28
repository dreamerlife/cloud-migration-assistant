package com.cma.discovery.api;

import com.cma.common.ApiResponse;
import com.cma.common.Permission;
import com.cma.common.RequirePerm;
import com.cma.common.TenantAware;
import com.cma.discovery.app.AgentInstallService;
import com.cma.discovery.domain.CollectTaskJumpHost;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Agent 安装接口（T3-02，D-03、ADR-10）：生成 7 天安装令牌与一键安装命令、经 SSH/WinRM 批量下发。
 * 写操作权限均为 TASK；归档项目由归档守卫返回 40302。
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/agents")
public class AgentController {

    private final AgentInstallService agentInstallService;

    public AgentController(AgentInstallService agentInstallService) {
        this.agentInstallService = agentInstallService;
    }

    /** 一键安装命令默认参数：控制台未配置地址时返回空字符串，由工程师在表单填写 */
    @GetMapping("/install-info")
    @RequirePerm(Permission.WORKBENCH)
    public ApiResponse<AgentDtos.InstallInfoResponse> installInfo(
            @AuthenticationPrincipal TenantAware principal, @PathVariable UUID projectId) {
        return ApiResponse.ok(AgentDtos.InstallInfoResponse.of(agentInstallService.installInfo()));
    }

    @PostMapping("/install-tokens")
    @RequirePerm(Permission.TASK)
    public ApiResponse<AgentDtos.InstallTokenResponse> createInstallToken(
            @AuthenticationPrincipal TenantAware principal,
            @PathVariable UUID projectId,
            @RequestBody(required = false) AgentDtos.InstallTokenRequest request) {
        AgentInstallService.CreateTokenCommand cmd = request == null
                ? new AgentInstallService.CreateTokenCommand(null, null, null, null)
                : new AgentInstallService.CreateTokenCommand(request.nodeId(), request.maxUses(),
                        request.serverAddr(), request.consoleUrl(), request.insecure());
        return ApiResponse.ok(AgentDtos.InstallTokenResponse.of(
                agentInstallService.createInstallToken(principal.tenantId(), projectId, principal.userId(), cmd)));
    }

    @PostMapping("/deploy")
    @RequirePerm(Permission.TASK)
    public ApiResponse<AgentDtos.DeployResponse> deploy(
            @AuthenticationPrincipal TenantAware principal,
            @PathVariable UUID projectId,
            @Valid @RequestBody AgentDtos.DeployRequest request) {
        List<CollectTaskJumpHost> jumpHosts = request.jumpHosts() == null ? List.of()
                : request.jumpHosts().stream()
                        .map(j -> new CollectTaskJumpHost(j.address(), j.credentialAlias()))
                        .toList();
        return ApiResponse.ok(AgentDtos.DeployResponse.of(
                agentInstallService.deploy(principal.tenantId(), projectId, principal.userId(),
                        new AgentInstallService.DeployCommand(request.nodeId(), request.method(),
                                request.targets(), request.credentialAlias(), jumpHosts,
                                request.concurrency(), request.fallbackToAgentless()))));
    }

    /** 远程控制 Agent：stop（停止采集）/ uninstall（卸载并清理服务与证书、工作目录） */
    @PostMapping("/control")
    @RequirePerm(Permission.TASK)
    public ApiResponse<AgentDtos.ControlResponse> control(
            @AuthenticationPrincipal TenantAware principal,
            @PathVariable UUID projectId,
            @Valid @RequestBody AgentDtos.ControlRequest request) {
        return ApiResponse.ok(AgentDtos.ControlResponse.of(
                agentInstallService.controlAgent(principal.tenantId(), projectId, principal.userId(),
                        request.hostId(), request.action())));
    }

    /** 查询远程控制指令状态与 Agent 回传的执行结果（issued / completed / failed / expired） */
    @GetMapping("/control/{controlId}")
    @RequirePerm(Permission.WORKBENCH)
    public ApiResponse<AgentDtos.ControlStatusResponse> controlStatus(
            @AuthenticationPrincipal TenantAware principal,
            @PathVariable UUID projectId,
            @PathVariable UUID controlId) {
        return ApiResponse.ok(AgentDtos.ControlStatusResponse.of(
                agentInstallService.controlStatus(principal.tenantId(), projectId, controlId)));
    }
}
