package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.CredentialDeleteRequest;
import com.cma.node.v1.CredentialResponse;
import com.cma.node.v1.CredentialStoreRequest;
import com.cma.nodegateway.domain.NodeOnlinePolicy;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeRepository;
import com.google.protobuf.ByteString;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 凭据下发到节点（T2-01）：控制台不保存凭据明文，只在请求内存中经节点 mTLS 流下发
 * {@code CredentialStoreRequest} / {@code CredentialDeleteRequest}，等待节点返回
 * {@code CredentialResponse}（seq = 0，不入上报账本）。节点离线或超时返回结构化错误。
 */
@Service
public class NodeCredentialService {

    private final NodeRepository nodes;
    private final NodeSessionRegistry sessions;
    private final Clock clock;
    private final Duration timeout;
    private final ConcurrentHashMap<String, Pending> pending = new ConcurrentHashMap<>();

    private record Pending(UUID nodeId, String action, CompletableFuture<CredentialResponse> future) {}

    public NodeCredentialService(NodeRepository nodes, NodeSessionRegistry sessions, Clock clock,
            @Value("${cma.node-gateway.credential-timeout-ms:5000}") long timeoutMs) {
        this.nodes = nodes;
        this.sessions = sessions;
        this.clock = clock;
        this.timeout = Duration.ofMillis(Math.max(1, timeoutMs));
    }

    /** 保存（或覆盖）节点 vault 中的凭据；明文只存在于本次调用与 mTLS 流中 */
    public boolean storeCredential(UUID tenantId, UUID projectId, UUID nodeId, String alias, String type,
            String username, byte[] secret, String passphrase, boolean autoDelete, String version) {
        requireOnlineCollectNode(tenantId, projectId, nodeId);
        String requestId = UUID.randomUUID().toString();
        CredentialStoreRequest request = CredentialStoreRequest.newBuilder()
                .setRequestId(requestId)
                .setAlias(alias == null ? "" : alias)
                .setType(type == null ? "" : type)
                .setUsername(username == null ? "" : username)
                .setSecret(ByteString.copyFrom(secret == null ? new byte[0] : secret))
                .setPassphrase(passphrase == null ? "" : passphrase)
                .setAutoDelete(autoDelete)
                .setCredentialVersion(version)
                .build();
        ConsoleMessage message = ConsoleMessage.newBuilder().setCredentialStoreRequest(request).build();
        String stored = await(requestId, nodeId, "store", message).getStoredVersion();
        if (!stored.isEmpty() && !stored.equals(version)) {
            throw new BizException(ErrorCode.CREDENTIAL_SYNC_FAILED, "节点返回的凭据版本不一致");
        }
        return !stored.isEmpty();
    }

    /** 删除节点 vault 中的凭据 */
    public void deleteCredential(UUID tenantId, UUID projectId, UUID nodeId, String alias, String expectedVersion) {
        requireOnlineCollectNode(tenantId, projectId, nodeId);
        String requestId = UUID.randomUUID().toString();
        CredentialDeleteRequest request = CredentialDeleteRequest.newBuilder()
                .setExpectedVersion(expectedVersion)
                .setRequestId(requestId)
                .setAlias(alias == null ? "" : alias)
                .build();
        ConsoleMessage message = ConsoleMessage.newBuilder().setCredentialDeleteRequest(request).build();
        await(requestId, nodeId, "delete", message);
    }

    /** 节点经长连接回传 CredentialResponse 时完成等待中的请求（由 NodeReportHandler 调用） */
    public void complete(UUID nodeId, CredentialResponse response) {
        if (nodeId == null || response == null || response.getRequestId().isEmpty()) {
            return;
        }
        Pending waiting = pending.get(response.getRequestId());
        if (waiting == null || !waiting.nodeId().equals(nodeId)) {
            return;
        }
        waiting.future().complete(response);
    }

    private CredentialResponse await(String requestId, UUID nodeId, String action, ConsoleMessage message) {
        Pending waiting = new Pending(nodeId, action, new CompletableFuture<>());
        pending.put(requestId, waiting);
        try {
            if (!sessions.send(nodeId.toString(), message)) {
                throw new BizException(ErrorCode.NODE_OFFLINE, "节点离线");
            }
            CredentialResponse response = waiting.future().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (response == null || !response.getOk() || !requestId.equals(response.getRequestId())
                    || !action.equals(response.getAction())) {
                throw new BizException(ErrorCode.CREDENTIAL_SYNC_FAILED, "凭据同步到节点失败");
            }
            return response;
        } catch (TimeoutException e) {
            throw new BizException(ErrorCode.CREDENTIAL_SYNC_FAILED, "凭据同步到节点超时");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.CREDENTIAL_SYNC_FAILED, "凭据同步到节点失败");
        } catch (ExecutionException e) {
            throw new BizException(ErrorCode.CREDENTIAL_SYNC_FAILED, "凭据同步到节点失败");
        } finally {
            pending.remove(requestId);
        }
    }

    private NodeRecord requireOnlineCollectNode(UUID tenantId, UUID projectId, UUID nodeId) {
        if (nodeId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "节点标识不能为空");
        }
        NodeRecord node = nodes.findById(nodeId)
                .filter(candidate -> candidate.tenantId().equals(tenantId)
                        && candidate.projectId().equals(projectId))
                .filter(candidate -> !candidate.isRevoked())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "节点不存在"));
        if (!"collect".equals(node.mode())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "仅采集节点可保存凭据");
        }
        sessions.find(nodeId.toString())
                .filter(session -> !session.isExpired(clock.instant(), NodeOnlinePolicy.OFFLINE_AFTER))
                .orElseThrow(() -> new BizException(ErrorCode.NODE_OFFLINE, "节点离线"));
        return node;
    }
}
