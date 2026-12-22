package com.cma.discovery.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.discovery.domain.CredentialMetadata;
import com.cma.discovery.domain.CredentialPayload;
import com.cma.discovery.domain.CredentialRepository;
import com.cma.discovery.domain.CredentialType;
import com.cma.discovery.domain.NodeCredentialChannel;
import com.cma.platform.audit.AuditActions;
import com.cma.platform.audit.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 凭据流转用例（T2-01）：控制台只保存别名与必要元数据；凭据明文只在请求内存中经
 * {@link NodeCredentialChannel} 下发到选中在线采集节点的 vault，节点确认后才写入元数据。
 * 审计动作 CREDENTIAL_USE 只记录别名、类型与节点，不记录任何敏感值。
 */
@Service
public class CredentialService {

    private final CredentialRepository repository;
    private final NodeCredentialChannel channel;
    private final AuditService auditService;
    private final Clock clock;

    public CredentialService(CredentialRepository repository, NodeCredentialChannel channel,
                             AuditService auditService, Clock clock) {
        this.repository = repository;
        this.channel = channel;
        this.auditService = auditService;
        this.clock = clock;
    }

    public List<CredentialMetadata> list(UUID tenantId, UUID projectId) {
        return repository.findByProject(tenantId, projectId);
    }

    /** 凭据是否被未结束的采集任务或有效采样作业占用（A-04）。 */
    public boolean inUse(UUID tenantId, UUID projectId, String alias) {
        return repository.inUse(tenantId, projectId, alias);
    }

    /**
     * 录入或更新凭据：先下发到选中节点 vault 并等待确认，成功后仅保存别名与元数据。
     * 同一别名已绑定其他节点时返回 40901，需先删除旧凭据，避免旧节点残留加密副本。
     */
    @Transactional
    public CredentialMetadata save(UUID tenantId, UUID projectId, UUID actor, String alias, UUID nodeId,
                                   String typeValue, String username, String secret, String passphrase,
                                   boolean autoDelete) {
        CredentialType type = CredentialType.parse(typeValue);
        repository.lockAlias(tenantId, projectId, alias);
        CredentialMetadata existing = repository.find(tenantId, projectId, alias).orElse(null);
        if (existing != null && !existing.nodeId().equals(nodeId)) {
            throw new BizException(ErrorCode.CONFLICT, "凭据已保存在其他节点，请先删除");
        }
        if (existing != null) {
            existing.requireReady();
            if (repository.inUse(tenantId, projectId, alias)) {
                throw new BizException(ErrorCode.CONFLICT, "凭据使用中");
            }
        }
        CredentialPayload payload = new CredentialPayload(alias, type, username,
                secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8), passphrase, autoDelete);
        boolean vaultVersioned = channel.store(tenantId, projectId, nodeId, payload);

        Instant now = clock.instant();
        CredentialMetadata metadata = new CredentialMetadata(tenantId, projectId, alias, type, nodeId, autoDelete,
                existing == null ? now : existing.createdAt(), now, payload.version(), vaultVersioned, "ready");
        repository.upsert(metadata);
        auditService.record(tenantId, actor, projectId, AuditActions.CREDENTIAL_USE, alias,
                Map.of("action", "store", "alias", alias, "type", type.value(),
                        "nodeId", nodeId.toString(), "autoDelete", autoDelete));
        return metadata;
    }

    /** 删除凭据：先让节点 vault 删除并确认，成功后再删除控制台元数据 */
    public void delete(UUID tenantId, UUID projectId, UUID actor, String alias) {
        CredentialMetadata metadata = repository.find(tenantId, projectId, alias)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "凭据不存在"));
        remove(metadata, actor, "delete");
    }

    /** 只有任务登记的主凭据版本能参与异步清理。历史任务没有绑定时保留凭据。 */
    public boolean releaseAfterTask(UUID tenantId, UUID projectId, UUID actor, String alias, String version) {
        CredentialMetadata metadata = repository.find(tenantId, projectId, alias).orElse(null);
        if (metadata == null || !metadata.autoDelete() || !metadata.version().equals(version)) {
            return false;
        }
        remove(metadata, actor, "auto_delete");
        return true;
    }

    private void remove(CredentialMetadata metadata, UUID actor, String action) {
        UUID tenantId = metadata.tenantId();
        UUID projectId = metadata.projectId();
        String alias = metadata.alias();
        repository.beginDelete(metadata);
        try {
            channel.delete(tenantId, projectId, metadata.nodeId(), alias,
                    metadata.vaultVersioned() ? metadata.version() : "");
            if (!repository.delete(metadata)) {
                throw new BizException(ErrorCode.CONFLICT, "凭据版本已变更");
            }
        } catch (RuntimeException failure) {
            repository.failDelete(metadata);
            auditService.record(tenantId, actor, projectId, AuditActions.CREDENTIAL_USE, alias,
                    Map.of("action", action, "nodeId", metadata.nodeId().toString(), "result", "failed"));
            throw failure;
        }
        auditService.record(tenantId, actor, projectId, AuditActions.CREDENTIAL_USE, alias,
                Map.of("action", action, "alias", alias, "type", metadata.type().value(),
                        "nodeId", metadata.nodeId().toString(), "autoDelete", metadata.autoDelete()));
    }
}
