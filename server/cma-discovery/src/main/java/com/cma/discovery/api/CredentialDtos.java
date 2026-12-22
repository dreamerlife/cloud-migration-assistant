package com.cma.discovery.api;

import com.cma.discovery.domain.CredentialMetadata;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

/** 凭据接口请求与响应（T2-01）；响应不包含任何凭据明文或用户名。 */
public final class CredentialDtos {

    private CredentialDtos() {}

    /** 录入凭据请求；secret 只在请求内存与节点 mTLS 流中使用，不落库、不写日志 */
    public record SaveRequest(
            @NotBlank(message = "不能为空")
            @Size(max = 64, message = "最大为 64")
            @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]*", message = "格式不正确") String alias,
            @NotNull(message = "不能为空") UUID nodeId,
            @NotBlank(message = "不能为空")
            @Pattern(regexp = "ssh_password|ssh_key|winrm_password|cloud_ak_sk",
                    message = "取值为 ssh_password、ssh_key、winrm_password 或 cloud_ak_sk") String type,
            @NotBlank(message = "不能为空") @Size(max = 128, message = "最大为 128") String username,
            @NotBlank(message = "不能为空") @Size(max = 16384, message = "最大为 16384") String secret,
            @Size(max = 256, message = "最大为 256") String passphrase,
            boolean autoDelete) {}

    /** 凭据元数据响应（控制台只保存别名与必要元数据；inUse 表示采集或采样仍占用该别名） */
    public record CredentialResponse(String alias, String type, UUID nodeId, boolean autoDelete,
                                     Instant createdAt, Instant updatedAt, String cleanupStatus, boolean inUse) {

        public static CredentialResponse of(CredentialMetadata metadata) {
            return of(metadata, false);
        }

        public static CredentialResponse of(CredentialMetadata metadata, boolean inUse) {
            return new CredentialResponse(metadata.alias(), metadata.type().value(), metadata.nodeId(),
                    metadata.autoDelete(), metadata.createdAt(), metadata.updatedAt(), metadata.cleanupStatus(),
                    inUse);
        }
    }
}
