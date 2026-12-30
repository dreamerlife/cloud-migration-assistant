package com.cma.nodegateway.app;

import com.cma.common.BizException;
import com.cma.common.ErrorCode;
import com.cma.nodegateway.domain.NodeRecord;
import com.cma.nodegateway.domain.NodeRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 节点管理（T1-08）：按项目列出节点、注销节点并断开其长连接。 */
@Service
public class NodeManagementService {

    private final NodeRepository nodes;
    private final NodeSessionRegistry sessions;
    private final Clock clock;

    public NodeManagementService(NodeRepository nodes, NodeSessionRegistry sessions, Clock clock) {
        this.nodes = nodes;
        this.sessions = sessions;
        this.clock = clock;
    }

    /** 按项目列出节点，在线状态由最后活跃时间派生（90 秒未收到消息即离线） */
    public List<NodeView> list(UUID tenantId, UUID projectId) {
        Instant now = clock.instant();
        return nodes.findByProject(tenantId, projectId).stream()
                .map(node -> new NodeView(node, node.isOnline(now)))
                .toList();
    }

    /** 节点与派生在线状态 */
    public record NodeView(NodeRecord node, boolean online) {}

    /** 租户内节点名称批量只读查询（供展示投影使用） */
    public Map<UUID, String> names(UUID tenantId, Collection<UUID> nodeIds) {
        Map<UUID, String> names = new HashMap<>();
        if (tenantId == null || nodeIds == null || nodeIds.isEmpty()) {
            return names;
        }
        for (NodeRecord node : nodes.findByIds(tenantId, nodeIds)) {
            names.put(node.id(), node.name());
        }
        return names;
    }

    /** 注销节点：标记已注销并立即关闭其活跃连接；重复注销返回 40401 */
    @Transactional
    public void revoke(UUID tenantId, UUID projectId, UUID nodeId) {
        NodeRecord node = nodes.findById(nodeId)
                .filter(candidate -> candidate.tenantId().equals(tenantId)
                        && candidate.projectId().equals(projectId))
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "节点不存在"));
        if (node.isRevoked()) {
            throw new BizException(ErrorCode.NOT_FOUND, "节点不存在");
        }
        nodes.revoke(node.id(), tenantId, clock.instant());
        sessions.close(node.id().toString());
    }
}
