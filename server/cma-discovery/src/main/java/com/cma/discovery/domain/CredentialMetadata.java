package com.cma.discovery.domain;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;

import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 凭据元数据（T2-01）：控制台只保存别名、类型、所在节点与自动删除标记等必要元数据，
 * 不保存用户名、密码、私钥或口令等明文/敏感内容。
 */
public record CredentialMetadata(UUID tenantId, UUID projectId, String alias, CredentialType type, UUID nodeId,
                                 boolean autoDelete, Instant createdAt, Instant updatedAt,
                                 String version, boolean vaultVersioned, String cleanupStatus) {

    /** 未带凭据版本的历史记录。 */
    public CredentialMetadata(UUID tenantId, UUID projectId, String alias, CredentialType type, UUID nodeId,
                              boolean autoDelete, Instant createdAt, Instant updatedAt) {
        this(tenantId, projectId, alias, type, nodeId, autoDelete, createdAt, updatedAt, "", false, "ready");
    }

    public void requireReady() {
        if (!"ready".equals(cleanupStatus)) {
            throw new BizException(ErrorCode.CONFLICT, "凭据清理尚未确认");
        }
    }

    public static final int MAX_ALIAS_LENGTH = 64;
    private static final Pattern ALIAS_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");

    public CredentialMetadata {
        if (tenantId == null || projectId == null || nodeId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "租户、项目与节点标识不能为空");
        }
        if (alias == null || alias.isBlank() || alias.length() > MAX_ALIAS_LENGTH
                || !ALIAS_PATTERN.matcher(alias).matches()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "凭据别名格式非法");
        }
        if (type == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "凭据类型不能为空");
        }
        if (createdAt == null || updatedAt == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "时间不能为空");
        }
    }
}
