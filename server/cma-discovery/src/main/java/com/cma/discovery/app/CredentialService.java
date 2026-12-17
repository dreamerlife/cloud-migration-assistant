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

    /**
     * 录入或更新凭据：先下发到选中节点 vault 并等待确认，成功后仅保存别名与元数据。
     * 同一别名已绑定其他节点时返回 40901，需先删除旧凭据，避免旧节点残留加密副本。
     */
    public CredentialMetadata save(UUID tenantId, UUID projectId, UUID actor, String alias, UUID nodeId,
                                   String typeValue, String username, String secret, String passphrase,
                                   boolean autoDelete) {
        CredentialType type = CredentialType.parse(typeValue);
        CredentialMetadata existing = repository.find(tenantId, projectId, alias).orElse(null);
        if (existing != null && !existing.nodeId().equals(nodeId)) {
            throw new BizException(ErrorCode.CONFLICT, "凭据已保存在其他节点，请先删除");
        }
        CredentialPayload payload = new CredentialPayload(alias, type, username,
                secret == null ? new byte[0] : secret.getBytes(StandardCharsets.UTF_8), passphrase, autoDelete);
        channel.store(tenantId, projectId, nodeId, payload);

        Instant now = clock.instant();
        CredentialMetadata metadata = new CredentialMetadata(tenantId, projectId, alias, type, nodeId, autoDelete,
                existing == null ? now : existing.createdAt(), now);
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
        channel.delete(tenantId, projectId, metadata.nodeId(), alias);
        repository.delete(tenantId, projectId, alias);
        auditService.record(tenantId, actor, projectId, AuditActions.CREDENTIAL_USE, alias,
                Map.of("action", "delete", "alias", alias, "type", metadata.type().value(),
                        "nodeId", metadata.nodeId().toString(), "autoDelete", metadata.autoDelete()));
    }

    /**
     * 采集任务完成后的自动删除入口（T2-07 在任务结束时调用）：
     * 仅当凭据设置了 autoDelete 时删除节点 vault 中的凭据与控制台元数据；返回是否执行了删除。
     */
    public boolean releaseAfterTask(UUID tenantId, UUID projectId, UUID actor, String alias) {
        CredentialMetadata metadata = repository.find(tenantId, projectId, alias).orElse(null);
        if (metadata == null || !metadata.autoDelete()) {
            return false;
        }
        channel.delete(tenantId, projectId, metadata.nodeId(), alias);
        repository.delete(tenantId, projectId, alias);
        auditService.record(tenantId, actor, projectId, AuditActions.CREDENTIAL_USE, alias,
                Map.of("action", "auto_delete", "alias", alias, "type", metadata.type().value(),
                        "nodeId", metadata.nodeId().toString(), "autoDelete", true));
        return true;
    }
}
