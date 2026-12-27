package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.node.v1.AgentControlRequest;
import com.cma.node.v1.CollectTask;
import com.cma.node.v1.ConsoleMessage;
import com.cma.node.v1.TaskControl;
import com.cma.nodegateway.domain.NodeOnlinePolicy;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeRepository;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 采集任务下发与取消（T2-07）：经项目在线采集节点的 mTLS 长连接发送
 * {@code CollectTask} / {@code TaskControl}；节点离线、非采集节点、已注销或不在项目内返回结构化错误。
 * 任务执行结果由节点经 {@code TaskEvent} / {@code HostBatch} / {@code ConnectionBatch} / {@code AuditBatch} 异步上报。
 */
@Service
public class NodeTaskService {

    private final NodeRepository nodes;
    private final NodeSessionRegistry sessions;
    private final Clock clock;

    public NodeTaskService(NodeRepository nodes, NodeSessionRegistry sessions, Clock clock) {
        this.nodes = nodes;
        this.sessions = sessions;
        this.clock = clock;
    }

    /** 下发采集任务（CollectTask） */
    public void dispatch(UUID tenantId, UUID projectId, UUID nodeId, CollectTask task) {
        requireOnlineCollectNode(tenantId, projectId, nodeId);
        ConsoleMessage message = ConsoleMessage.newBuilder().setCollectTask(task).build();
        if (!sessions.send(nodeId.toString(), message)) {
            throw new BizException(ErrorCode.NODE_OFFLINE, "节点离线");
        }
    }

    /** 下发取消指令（TaskControl{action: "cancel"}） */
    public void cancel(UUID tenantId, UUID projectId, UUID nodeId, String taskId) {
        requireOnlineCollectNode(tenantId, projectId, nodeId);
        ConsoleMessage message = ConsoleMessage.newBuilder()
                .setTaskControl(TaskControl.newBuilder().setTaskId(taskId == null ? "" : taskId)
                        .setAction("cancel"))
                .build();
        if (!sessions.send(nodeId.toString(), message)) {
            throw new BizException(ErrorCode.NODE_OFFLINE, "节点离线");
        }
    }

    /**
     * 下发 Agent 远程控制（stop | uninstall）：广播到项目内所有在线采集节点（节点按 host_ip 匹配连接的 Agent）。
     * 指令携带控制台生成的 controlId 与有效期；采集节点只对当前活跃的 Agent 实例下发，过期失效。
     * 项目内无在线采集节点时返回 50301。
     */
    public void agentControl(UUID tenantId, UUID projectId, String hostIp, String action,
                             UUID controlId, Instant issuedAt, Instant expiresAt) {
        if (hostIp == null || hostIp.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "主机 IP 不能为空");
        }
        if (!"stop".equals(action) && !"uninstall".equals(action)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "控制动作取值为 stop 或 uninstall");
        }
        if (controlId == null || issuedAt == null || expiresAt == null || !expiresAt.isAfter(issuedAt)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "控制指令标识与有效期无效");
        }
        List<NodeRecord> projectNodes = nodes.findByProject(tenantId, projectId);
        ConsoleMessage message = ConsoleMessage.newBuilder()
                .setAgentControlRequest(AgentControlRequest.newBuilder()
                        .setHostIp(hostIp.trim())
                        .setAction(action)
                        .setControlId(controlId.toString())
                        .setIssuedAt(issuedAt.getEpochSecond())
                        .setExpiresAt(expiresAt.getEpochSecond()))
                .build();
        int sent = 0;
        for (NodeRecord node : projectNodes) {
            if (node.isRevoked() || !"collect".equals(node.mode())) {
                continue;
            }
            boolean online = sessions.find(node.id().toString())
                    .filter(session -> !session.isExpired(clock.instant(), NodeOnlinePolicy.OFFLINE_AFTER))
                    .isPresent();
            if (online && sessions.send(node.id().toString(), message)) {
                sent++;
            }
        }
        if (sent == 0) {
            throw new BizException(ErrorCode.NODE_OFFLINE, "项目内没有在线的采集节点");
        }
    }

    /** 下发逐主机采样控制（start_sampling | stop_sampling，A-04）。 */
    public void samplingControl(UUID tenantId, UUID projectId, UUID nodeId, String taskId, String action,
                                com.cma.node.v1.SamplingControl control) {
        requireOnlineCollectNode(tenantId, projectId, nodeId);
        ConsoleMessage message = ConsoleMessage.newBuilder()
                .setTaskControl(TaskControl.newBuilder()
                        .setTaskId(taskId == null ? "" : taskId)
                        .setAction(action)
                        .setSampling(control))
                .build();
        if (!sessions.send(nodeId.toString(), message)) {
            throw new BizException(ErrorCode.NODE_OFFLINE, "节点离线");
        }
    }

    /** 节点在线、为采集节点且已协商持续采样能力时返回 true。 */
    public boolean samplingNodeOnline(UUID tenantId, UUID projectId, UUID nodeId) {
        try {
            requireOnlineCollectNode(tenantId, projectId, nodeId);
        } catch (BizException e) {
            return false;
        }
        return sessions.find(nodeId.toString())
                .map(session -> !session.isExpired(clock.instant(), NodeOnlinePolicy.OFFLINE_AFTER)
                        && session.isSamplingNegotiated())
                .orElse(false);
    }

    private void requireOnlineCollectNode(UUID tenantId, UUID projectId, UUID nodeId) {
        if (nodeId == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "节点标识不能为空");
        }
        NodeRecord node = nodes.findById(nodeId)
                .filter(candidate -> candidate.tenantId().equals(tenantId)
                        && candidate.projectId().equals(projectId))
                .filter(candidate -> !candidate.isRevoked())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "节点不存在"));
        if (!"collect".equals(node.mode())) {
            throw new BizException(ErrorCode.BAD_REQUEST, "仅采集节点可执行采集任务");
        }
        sessions.find(nodeId.toString())
                .filter(session -> !session.isExpired(clock.instant(), NodeOnlinePolicy.OFFLINE_AFTER))
                .orElseThrow(() -> new BizException(ErrorCode.NODE_OFFLINE, "节点离线"));
    }
}
