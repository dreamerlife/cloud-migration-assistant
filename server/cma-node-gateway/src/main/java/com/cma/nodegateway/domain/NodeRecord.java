package com.cma.nodegateway.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * 已注册节点（T1-08）。节点按项目注册（用户决定：node 表增加 project_id），
 * 在线状态由 {@link NodeOnlinePolicy} 从 {@code lastSeen} 派生。
 */
public record NodeRecord(UUID id, UUID tenantId, UUID projectId, String mode, String name, String version,
                         String certSerial, Instant certExpiresAt, Instant registeredAt, Instant lastSeen,
                         long lastSeq, Instant revokedAt, String agentAdvertiseAddr) {

    /** 兼容历史构造：未上报 Agent 接入地址时为空 */
    public NodeRecord(UUID id, UUID tenantId, UUID projectId, String mode, String name, String version,
                      String certSerial, Instant certExpiresAt, Instant registeredAt, Instant lastSeen,
                      long lastSeq, Instant revokedAt) {
        this(id, tenantId, projectId, mode, name, version, certSerial, certExpiresAt, registeredAt, lastSeen,
                lastSeq, revokedAt, null);
    }

    public NodeRecord {
        if (id == null || tenantId == null || projectId == null) {
            throw new IllegalArgumentException("id, tenantId and projectId are required");
        }
        if (mode == null || mode.isBlank()) {
            throw new IllegalArgumentException("mode is required");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public boolean isOnline(Instant now) {
        return !isRevoked() && NodeOnlinePolicy.isOnline(lastSeen, now);
    }

    /** 证书是否进入续签窗口（到期前 30 天） */
    public boolean shouldRenewCertificate(Instant now) {
        return NodeOnlinePolicy.shouldRenew(certExpiresAt, now);
    }

    /** 用新的握手信息与证书更新节点（不可变记录，返回新实例） */
    public NodeRecord withVersion(String newVersion) {
        return new NodeRecord(id, tenantId, projectId, mode, name, newVersion, certSerial, certExpiresAt,
                registeredAt, lastSeen, lastSeq, revokedAt, agentAdvertiseAddr);
    }

    public NodeRecord withCertificate(String serial, Instant expiresAt) {
        return new NodeRecord(id, tenantId, projectId, mode, name, version, serial, expiresAt, registeredAt,
                lastSeen, lastSeq, revokedAt, agentAdvertiseAddr);
    }
}
