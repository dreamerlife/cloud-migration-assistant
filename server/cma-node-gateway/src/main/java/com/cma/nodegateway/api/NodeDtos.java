package com.cma.nodegateway.api;

import com.cma.nodegateway.app.NodeManagementService;
import com.cma.nodegateway.app.NodeRegistrationService;
import com.cma.nodegateway.domain.NodeRecord;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

/** 节点管理接口的请求与响应（T1-08） */
public final class NodeDtos {

    private NodeDtos() {}

    /** 生成注册令牌的请求；mode 取 collect | migrate */
    public record RegistrationTokenRequest(
            @NotBlank(message = "不能为空")
            @Pattern(regexp = "collect|migrate", message = "取值为 collect 或 migrate") String mode) {}

    /** 注册令牌响应：明文令牌只在此处返回一次 */
    public record RegistrationTokenResponse(String token, String mode, Instant expiresAt) {

        public static RegistrationTokenResponse of(NodeRegistrationService.CreatedToken created) {
            return new RegistrationTokenResponse(created.token(), created.record().mode(),
                    created.record().expiresAt());
        }
    }

    /** 节点列表项 */
    public record NodeResponse(UUID id, UUID projectId, String mode, String name, String version, boolean online,
                               Instant lastSeen, Instant registeredAt, Instant certExpiresAt, long lastSeq,
                               boolean revoked, String agentAdvertiseAddr) {

        public static NodeResponse of(NodeManagementService.NodeView view) {
            NodeRecord node = view.node();
            return new NodeResponse(node.id(), node.projectId(), node.mode(), node.name(), node.version(),
                    view.online(), node.lastSeen(), node.registeredAt(), node.certExpiresAt(), node.lastSeq(),
                    node.isRevoked(), node.agentAdvertiseAddr());
        }
    }

    /** 节点接入信息（T1-12）：前端生成注册命令时使用；未配置接入地址时为 null */
    public record RegistrationInfoResponse(String grpcAddress) {}

    /** 节点注册请求：令牌 + 节点名 + PKCS#10 CSR（PEM） */
    public record NodeRegistrationRequest(
            @NotBlank(message = "不能为空") String token,
            @NotBlank(message = "不能为空") @Size(max = 64, message = "最大为 64") String name,
            @NotBlank(message = "不能为空") String csrPem) {}

    /** 注册响应：节点标识、节点证书与 CA 证书 */
    public record NodeRegistrationResponse(UUID nodeId, String mode, String certificatePem, String caCertificatePem,
                                           Instant expiresAt) {

        public static NodeRegistrationResponse of(NodeRegistrationService.Registration registration) {
            NodeRecord node = registration.node();
            return new NodeRegistrationResponse(node.id(), node.mode(), registration.certificatePem(),
                    registration.caCertificatePem(), node.certExpiresAt());
        }
    }
}
