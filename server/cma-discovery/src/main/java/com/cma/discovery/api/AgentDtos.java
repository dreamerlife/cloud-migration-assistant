package com.cma.discovery.api;

import com.cma.discovery.app.AgentInstallService;
import com.cma.discovery.app.AgentInstallService.CreatedInstallToken;
import com.cma.discovery.domain.AgentDeployResult;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Agent 安装相关接口请求/响应 DTO（T3-02）。
 */
public final class AgentDtos {

    private AgentDtos() {}

    public record InstallTokenRequest(UUID nodeId, Integer maxUses, String serverAddr, String consoleUrl,
                                      Boolean insecure) {
    }

    /** 一键安装命令默认参数（控制台配置）：Agent 接入地址、控制台地址与是否跳过证书校验 */
    public record InstallInfoResponse(String serverAddr, String consoleUrl, boolean insecure) {

        public static InstallInfoResponse of(AgentInstallService.InstallInfo info) {
            return new InstallInfoResponse(info.serverAddr(), info.consoleUrl(), info.insecure());
        }
    }

    public record InstallTokenResponse(UUID id, String token, Instant expiresAt, int maxUses,
                                       String serverAddr, String installCommand, String installCommandWindows) {
        public static InstallTokenResponse of(CreatedInstallToken created) {
            return new InstallTokenResponse(created.id(), created.token(), created.expiresAt(),
                    created.maxUses(), created.serverAddr(), created.installCommand(),
                    created.installCommandWindows());
        }
    }

    public record ControlRequest(
            @NotNull UUID hostId,
            @NotBlank @Pattern(regexp = "stop|uninstall", message = "取值为 stop 或 uninstall") String action) {
    }

    public record ControlResponse(UUID hostId, String hostIp, String action) {
        public static ControlResponse of(AgentInstallService.AgentControlResult result) {
            return new ControlResponse(result.hostId(), result.hostIp(), result.action());
        }
    }

    public record DeployRequest(
            @NotNull UUID nodeId,
            String method,
            @NotEmpty List<String> targets,
            @NotBlank String credentialAlias,
            List<CollectTaskDtos.JumpHostRequest> jumpHosts,
            Integer concurrency,
            Boolean fallbackToAgentless) {
    }

    public record SkippedHost(String target, String osName, String osVersion, String reason) {
    }

    public record DeployResponse(
            UUID deployTaskId,
            UUID agentlessTaskId,
            UUID tokenId,
            Instant tokenExpiresAt,
            List<String> supportedTargets,
            List<SkippedHost> unsupportedSkipped,
            int unsupportedSkippedCount,
            int agentlessFallbackCount,
            int ebpfFallbackCount) {
        public static DeployResponse of(AgentDeployResult result) {
            return new DeployResponse(
                    result.deployTaskId(),
                    result.agentlessTaskId(),
                    result.tokenId(),
                    result.tokenExpiresAt(),
                    result.supportedTargets(),
                    result.unsupportedSkipped().stream()
                            .map(s -> new SkippedHost(s.target(), s.osName(), s.osVersion(), s.reason()))
                            .toList(),
                    result.unsupportedSkippedCount(),
                    result.agentlessFallbackCount(),
                    result.ebpfFallbackCount());
        }
    }
}
